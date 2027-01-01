package com.amplayer.navidrome.ui.artwork

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkFeatheredFrozenFrame
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkMeltGradientCanvas
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionPhase
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.diagnostics.ActiveBackdropOwner
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkCachePolicy
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomSuppressDynamicStageBacking
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import ui.feice.mochi.anim.mochiReduceMotion

private data class AlbumDetailWarmContext(val album: Album, val songs: List<Song>)
private val albumWarmContexts = ConcurrentHashMap<String, Pair<Any, AlbumDetailWarmContext>>()

internal fun shouldDisableAlbumDetailStageRenderEffect(
    isClosing: Boolean, isBackingSuppressed: Boolean, hasClosingControllerFrame: Boolean, stageClearedOffScreen: Boolean,
): Boolean = isClosing && (isBackingSuppressed || hasClosingControllerFrame || stageClearedOffScreen)

internal fun shouldPauseAlbumDecoderOnPreTransitionCapture(canCaptureLive: Boolean, hasResolvedFrame: Boolean): Boolean =
    canCaptureLive && hasResolvedFrame

/**
 * Full-bleed Album Detail animated artwork backdrop state with strict zero-decoder scaling/drag
 * gating: fresh `OPENING` scales `firstFramePoster` and starts at `0ms` once settled; `DRAGGING`/
 * `CANCELING` and Now Playing occlusion recovery hold `pausedCurrentFrame` and resume in place.
 */
@Composable
internal fun rememberAlbumDetailAnimatedArtworkState(
    album: Album?, songs: List<Song>, staticBitmap: Bitmap?,
    isZoomTransitioning: Boolean, isNavTransitioning: Boolean, zoomPhase: JellyZoomPhase? = null,
): Pair<AnimatedArtworkRuntime?, AnimatedArtworkPageState> {
    val runtime = rememberAnimatedArtworkRuntime()
    val localZoomController = LocalAlbumZoomController.current
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val isBrowseUnoccluded by remember(browseBackdropAllowed) { derivedStateOf { browseBackdropAllowed() } }
    val nowPlayingExpanded by (runtime?.nowPlayingExpanded ?: remember { MutableStateFlow(false) }).collectAsStateWithLifecycle()

    val settledHandoffLatched = localZoomController?.settledHandoffLatched ?: !isZoomTransitioning
    val isOpeningZoom = zoomPhase == JellyZoomPhase.OPENING || (zoomPhase == null && isZoomTransitioning)
    val isDraggingZoom = zoomPhase == JellyZoomPhase.DRAGGING || zoomPhase == JellyZoomPhase.CANCELING
    val isClosingZoom = zoomPhase == JellyZoomPhase.CLOSING
    val pageTransitionSettled = (zoomPhase == null || (zoomPhase == JellyZoomPhase.SETTLED && settledHandoffLatched)) && !isNavTransitioning
    val warmKey = album?.let { "${it.serverId.value}:${it.id}:${AnimatedArtworkOwner.ALBUM.wireKey}" }
    var latchedOrigin by remember(warmKey) { mutableStateOf(AnimatedArtworkEntryOrigin.FRESH_ENTRY) }
    val effectiveOrigin = AnimatedArtworkPlaybackGate.reduceAlbumDetailEntryOrigin(
        latchedOrigin, isOpeningZoom, isDraggingZoom, isClosingZoom, nowPlayingExpanded,
        pageTransitionSettled && !isDraggingZoom && !isClosingZoom && !nowPlayingExpanded,
    )
    val state = rememberAnimatedArtworkPageState(
        runtime, AnimatedArtworkOwner.ALBUM, album, songs, staticBitmap, pageTransitionSettled,
        album != null && isBrowseUnoccluded, isAudioPlaying = true, isSubViewBlocking = false,
        preserveActivePlaybackDuringTransition = isDraggingZoom || isClosingZoom || isNavTransitioning,
        isExiting = isClosingZoom, isDragging = isDraggingZoom, entryOrigin = effectiveOrigin,
    )
    val contextToken = remember { Any() }
    SideEffect {
        if (latchedOrigin != effectiveOrigin) latchedOrigin = effectiveOrigin
        if (album != null && warmKey != null) albumWarmContexts[warmKey] = contextToken to AlbumDetailWarmContext(album, songs)
    }
    DisposableEffect(warmKey, contextToken) {
        onDispose { if (warmKey != null && albumWarmContexts[warmKey]?.first === contextToken) albumWarmContexts.remove(warmKey) }
    }
    return runtime to state
}

/**
 * Full-bleed top animated artwork backdrop for `AlbumDetailScreen` with scroll-locked translation,
 * zero-FBO direct opaque inverse-feather stage, deferred `OPENING` live stage inflation, pre-transition
 * live capture before pause, cold-open warm retry, and last-resort static cover fallback.
 */
@Composable
internal fun AlbumDetailAnimatedArtworkBackdropLayer(
    runtime: AnimatedArtworkRuntime?, pageState: AnimatedArtworkPageState, viewportWidth: Dp,
    viewportHeight: Dp, scrollOffsetPxProvider: () -> Float, zoomController: AlbumZoomController?,
    modifier: Modifier = Modifier, staticCoverFallback: ImageBitmap? = null,
) {
    val captureRegistrationToken = remember { arrayOfNulls<((Boolean) -> ImageBitmap?)>(1) }
    val resumeRegistrationToken = remember { arrayOfNulls<(() -> Unit)>(1) }
    if (runtime == null || !pageState.transition.hasAsset) {
        SideEffect {
            if (zoomController != null) {
                if (zoomController.activeDynamicLiveFrameCapture === captureRegistrationToken[0]) zoomController.activeDynamicLiveFrameCapture = null
                if (zoomController.activeDynamicResumeAfterPredictiveBackCancel === resumeRegistrationToken[0]) zoomController.activeDynamicResumeAfterPredictiveBackCancel = null
                zoomController.activeDynamicArtworkProgress = 0f; zoomController.activeDynamicBackdropColor = null
                zoomController.activeDynamicFrameBitmap = null; zoomController.activeDynamicEdgeMargins = VideoEdgeMargins()
            }
        }
        return
    }
    val density = LocalDensity.current
    val reduceMotion = mochiReduceMotion()
    val shouldRenderDynamicLayer by remember(pageState.handoffProgressProvider) {
        derivedStateOf { pageState.handoffProgressProvider() > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD }
    }
    val viewportAspect = if (viewportHeight.value > 1f) viewportWidth.value / viewportHeight.value else 0.45f
    val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(pageState.videoAspectRatio, viewportAspect, isNowPlaying = false)
    val heroStageHeight = viewportHeight * stageFraction
    val heroStageHeightPx = with(density) { heroStageHeight.toPx().coerceAtLeast(1f) }
    val viewportHeightPx = with(density) { viewportHeight.toPx().coerceAtLeast(1f) }
    val meltSpec = remember(pageState.edgeSample, stageFraction, pageState.albumMeltSpec) {
        pageState.edgeSample?.let { AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(it, stageFraction = stageFraction) } ?: pageState.albumMeltSpec
    }
    val stageHandle = remember { FeatheredArtworkStageHandle() }
    val hasCommittedLiveFrame = stageHandle.hasCommittedLiveFrame; val requestKey = pageState.transition.requestKey
    val nowPlayingExpanded by runtime.nowPlayingExpanded.collectAsStateWithLifecycle()
    var pausedCurrentFrame by remember(requestKey) { mutableStateOf<ImageBitmap?>(null) }
    var hasFreshPausedFrame by remember(requestKey) { mutableStateOf(false) }
    var dragCaptureExhausted by remember(requestKey) { mutableStateOf(false) }
    var warmRecordedForKey by remember(requestKey) { mutableStateOf(false) }
    var hasMountedLiveTexture by remember(requestKey) { mutableStateOf(false) }
    var lastConsumedPlayerHandoffGen by remember(requestKey) {
        mutableStateOf(initialConsumedPlayerHandoffGeneration(runtime.playerHandoff.publishedFrozenFrame, nowPlayingExpanded))
    }
    val prevDecoderLive = remember(requestKey) { booleanArrayOf(false) }; val prevNowPlayingExpanded = remember(requestKey) { booleanArrayOf(false) }
    val prevIsDragging = remember(requestKey) { booleanArrayOf(false) }; val prevIsClosing = remember(requestKey) { booleanArrayOf(false) }
    val liveHandoffToken = remember { Any() }

    DisposableEffect(requestKey) { onDispose { pausedCurrentFrame = null; hasFreshPausedFrame = false; dragCaptureExhausted = false; hasMountedLiveTexture = false } }
    DisposableEffect(runtime, liveHandoffToken) { onDispose { runtime.liveHandoff.unregister(liveHandoffToken) } }
    DisposableEffect(zoomController) {
        onDispose {
            if (zoomController?.activeDynamicLiveFrameCapture === captureRegistrationToken[0]) zoomController?.activeDynamicLiveFrameCapture = null
            if (zoomController?.activeDynamicResumeAfterPredictiveBackCancel === resumeRegistrationToken[0]) zoomController?.activeDynamicResumeAfterPredictiveBackCancel = null
            captureRegistrationToken[0] = null; resumeRegistrationToken[0] = null
        }
    }

    fun captureLiveTextureNow(maxDim: Int = DEFAULT_FROZEN_FRAME_MAX_DIM_PX): ImageBitmap? = stageHandle.captureLiveFrameBitmap(maxDim)

    val zoomPhase = zoomController?.phase; val isOpening = zoomPhase == JellyZoomPhase.OPENING
    val isDragging = zoomPhase == JellyZoomPhase.DRAGGING || zoomPhase == JellyZoomPhase.CANCELING
    val isClosing = zoomPhase == JellyZoomPhase.CLOSING; val isInFlightOrDragging = isOpening || isDragging || isClosing
    val suppressDynamicStageBackingProvider = LocalAlbumZoomSuppressDynamicStageBacking.current
    val shouldMountLiveTexture = shouldMountAlbumDetailLiveTextureStage(hasMountedLiveTexture, isOpening, isDragging, isClosing)
    val latestScrollOffsetPxProvider by rememberUpdatedState(scrollOffsetPxProvider)
    val stageClearedOffScreen by remember(heroStageHeightPx) { derivedStateOf { isAlbumDetailStageClearedOffScreen(latestScrollOffsetPxProvider(), heroStageHeightPx) } }
    fun isStageRenderDisabledForClose(clearedOffScreen: Boolean): Boolean = shouldDisableAlbumDetailStageRenderEffect(
        isClosing, isClosing && suppressDynamicStageBackingProvider?.invoke() == true, zoomController?.activeDynamicFrameBitmap != null, clearedOffScreen,
    )
    val disableStageRenderForClose = isStageRenderDisabledForClose(stageClearedOffScreen)
    val albumKey = requestKey?.removeSuffix(":${AnimatedArtworkOwner.ALBUM.wireKey}")
    val liveDecoderPositionMs = runtime.videoPool.currentPositionMsSync(AnimatedArtworkOwner.ALBUM)
    val isActiveVisualPhase = pageState.transition.phase == AnimatedArtworkTransitionPhase.HANDOFF || pageState.transition.phase == AnimatedArtworkTransitionPhase.PLAYING
    val canRecordTrueFirstFrame = AnimatedArtworkPlaybackGate.isTrueFirstFrameCaptureEligible(pageState.playStartMode, liveDecoderPositionMs, pageState.isDecoderFirstFrameLive)
    val needsWarmRecord = !warmRecordedForKey && (!pageState.isCachedHit || pageState.firstFramePoster == null || pageState.edgeSample == null || (!pageState.posterCapturedAtFrameZero && canRecordTrueFirstFrame))

    // Bounded warm Frame-0 poster capture (540px) with cold-bloom visibility wait and 3-attempt retry.
    LaunchedEffect(requestKey, pageState.isDecoderFirstFrameLive, hasCommittedLiveFrame, isActiveVisualPhase, pageState.spec, needsWarmRecord) {
        if (requestKey == null || !pageState.isDecoderFirstFrameLive || !hasCommittedLiveFrame || !isActiveVisualPhase || !needsWarmRecord) return@LaunchedEffect
        val warmCtx = albumWarmContexts[requestKey]?.second; val spec = pageState.spec; if (warmCtx == null || spec == null) return@LaunchedEffect
        var waitFrames = 0
        while (!shouldAttemptColdWarmPosterCapture(pageState.isCachedHit, pageState.handoffProgressProvider()) && waitFrames < COLD_WARM_HANDOFF_WAIT_MAX_FRAMES) { withFrameNanos { }; waitFrames++ }
        var attempt = 0
        while (attempt < MAX_WARM_POSTER_CAPTURE_ATTEMPTS && !warmRecordedForKey) {
            if (attempt == 0) withFrameNanos { } else delay(WARM_POSTER_CAPTURE_RETRY_DELAY_MS)
            val livePhase = zoomController?.phase
            if (!pageState.isDecoderFirstFrameLive || !stageHandle.hasCommittedLiveFrame || stageClearedOffScreen || livePhase == JellyZoomPhase.DRAGGING || livePhase == JellyZoomPhase.CANCELING || livePhase == JellyZoomPhase.CLOSING) break
            val posMs = runtime.videoPool.currentPositionMsSync(AnimatedArtworkOwner.ALBUM)
            val isTrueFirst = AnimatedArtworkPlaybackGate.isTrueFirstFrameCaptureEligible(pageState.playStartMode, posMs, pageState.isDecoderFirstFrameLive)
            val captured = if (isTrueFirst || pageState.firstFramePoster == null) captureLiveTextureNow(DEFAULT_FROZEN_FRAME_MAX_DIM_PX) else pageState.firstFramePoster
            if (captured != null) {
                val analysis = runtime.recordWarmArtwork(warmCtx.album, warmCtx.songs, spec, captured, videoAspectRatio = pageState.videoAspectRatio, edgeSample = null, isTrueFirstFrame = isTrueFirst)
                warmRecordedForKey = true; pageState.onVideoArtworkAnalyzed(analysis); pageState.onWarmPosterRecorded(captured, isTrueFirst); break
            }
            attempt++
        }
    }

    // Bounded 1-frame async 384px drag capture fallback; falls back to poster/staticCoverFallback on exhaustion.
    LaunchedEffect(requestKey, isDragging) {
        if (!isDragging || requestKey == null) { dragCaptureExhausted = false; return@LaunchedEffect }
        runtime.videoPool.pauseOwner(AnimatedArtworkOwner.ALBUM, AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_DRAGGING)
        if (stageClearedOffScreen || hasFreshPausedFrame) return@LaunchedEffect
        withFrameNanos { }
        val captured = captureLiveTextureNow(MORPH_FROZEN_FRAME_MAX_DIM_PX)
        if (captured != null) {
            pausedCurrentFrame = captured; hasFreshPausedFrame = true; dragCaptureExhausted = false
            if (albumKey != null) runtime.liveHandoff.cacheCapturedFrame(albumKey, captured)
            if (zoomController != null && !stageClearedOffScreen) zoomController.activeDynamicFrameBitmap = captured
        } else {
            dragCaptureExhausted = true
            val fallback = pausedCurrentFrame ?: pageState.firstFramePoster ?: staticCoverFallback
            if (zoomController != null && !stageClearedOffScreen && zoomController.activeDynamicFrameBitmap == null && fallback != null) {
                zoomController.activeDynamicFrameBitmap = fallback
            }
        }
    }

    val freezeAndCaptureLatest = rememberUpdatedState<(Boolean) -> ImageBitmap?> { forDragging ->
        if (stageClearedOffScreen || !shouldRenderDynamicLayer) null
        else {
            val pauseReason = if (forDragging) {
                AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_DRAGGING
            } else AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_SCALING
            val existingFresh = pausedCurrentFrame?.takeIf { hasFreshPausedFrame }
            if (existingFresh != null) {
                runtime.videoPool.pauseOwner(AnimatedArtworkOwner.ALBUM, pauseReason)
                existingFresh
            } else {
                val canCaptureLive = shouldRenderDynamicLayer && stageHandle.hasCommittedLiveFrame &&
                    (pageState.isDecoderFirstFrameLive || prevDecoderLive[0])
                val captured = if (canCaptureLive) captureLiveTextureNow(resolveAlbumDetailTransitionCaptureMaxDimPx(forDragging)) else null
                val resolved = captured ?: pausedCurrentFrame ?: pageState.firstFramePoster ?: staticCoverFallback
                if (shouldPauseAlbumDecoderOnPreTransitionCapture(canCaptureLive, resolved != null)) runtime.videoPool.pauseOwner(AnimatedArtworkOwner.ALBUM, pauseReason)
                if (captured != null) {
                    pausedCurrentFrame = captured; hasFreshPausedFrame = true; dragCaptureExhausted = false
                    if (albumKey != null) runtime.liveHandoff.cacheCapturedFrame(albumKey, captured)
                }
                resolved
            }
        }
    }
    val stablePreTransitionCapture = remember(requestKey) { { forDragging: Boolean -> freezeAndCaptureLatest.value(forDragging) } }
    val resumeAfterPredictiveBackCancelLatest = rememberUpdatedState<() -> Unit> {
        hasFreshPausedFrame = false
        val spec = pageState.spec; val url = spec?.preferredVideoUrl(preferTall = true); val key = requestKey; val pool = runtime.videoPool.state.value
        if (key != null && spec != null && url != null && pageState.gateDecision.shouldDecodeNow && !nowPlayingExpanded &&
            !stageClearedOffScreen && zoomController?.phase == JellyZoomPhase.SETTLED && pool.owner == AnimatedArtworkOwner.ALBUM && !pool.isDecoding
        ) {
            runtime.videoPool.acquireAndPlay(
                AnimatedArtworkOwner.ALBUM, key, pageState.transition.requestGeneration, url, spec.headers,
                AnimatedArtworkCachePolicy.shouldWriteToDiskCache(spec, url), false, spec.mimeType, restartFromBeginning = false,
            )
        }
    }
    val stableResumeAfterPredictiveBackCancel = remember(requestKey) { { resumeAfterPredictiveBackCancelLatest.value() } }

    val enteringNowPlayingPreemption = nowPlayingExpanded && !prevNowPlayingExpanded[0]
    val justLostLiveDecoder = prevDecoderLive[0] && !pageState.isDecoderFirstFrameLive
    val enteringDragging = !prevIsDragging[0] && isDragging
    val enteringClosing = !prevIsClosing[0] && isClosing
    val currentMediaUrl = pageState.spec?.preferredVideoUrl(preferTall = true)
    val pendingPlayerHandoff = resolvePendingPlayerFrozenFrame(
        runtime.playerHandoff.publishedFrozenFrame, albumKey, currentMediaUrl,
        lastConsumedPlayerHandoffGen, isOpening, isDragging, isClosing, pageState.displayFrameRole, nowPlayingExpanded,
    )
    val cachedHandoffFrame = if (albumKey != null && pausedCurrentFrame == null) {
        runtime.liveHandoff.peekFor(albumKey, currentMediaUrl, captureFrame = false)?.frameBitmap
    } else null
    val needsSyncCapture = shouldCaptureCurrentFrameOnFreeze(
        shouldRenderDynamicLayer = shouldRenderDynamicLayer, isLayerHiddenOrOffScreen = stageClearedOffScreen,
        isDecoderLiveOrJustPaused = (pageState.isDecoderFirstFrameLive || prevDecoderLive[0]) && hasCommittedLiveFrame,
        enteringFreezeTransition = enteringDragging || enteringClosing || enteringNowPlayingPreemption,
        justLostLiveDecoder = justLostLiveDecoder && pausedCurrentFrame == null && pageState.firstFramePoster == null && cachedHandoffFrame == null,
        hasFreshPausedFrame = hasFreshPausedFrame,
    )
    // Capture BEFORE pauseOwner so hardware TextureView buffers are never invalidated prior to readback.
    val immediateCaptured = if (needsSyncCapture) captureLiveTextureNow(resolveAlbumDetailSyncFreezeCaptureMaxDimPx(enteringClosing, isDragging)) else null
    if (enteringDragging && !hasFreshPausedFrame) runtime.videoPool.pauseOwner(AnimatedArtworkOwner.ALBUM, AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_DRAGGING)
    else if (enteringClosing && !hasFreshPausedFrame) runtime.videoPool.pauseOwner(AnimatedArtworkOwner.ALBUM, AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_SCALING)

    val (activeFrozenFrame, shouldShowFrozenFrame) = resolveAlbumDetailFrozenFrameState(
        displayFrameRole = pageState.displayFrameRole, isClosing = isClosing, isDragging = isDragging,
        shouldRenderDynamicLayer = shouldRenderDynamicLayer, isDecoderFirstFrameLive = pageState.isDecoderFirstFrameLive,
        shouldDecodeNow = pageState.gateDecision.shouldDecodeNow, hasFreshPausedFrame = hasFreshPausedFrame,
        immediateCaptured = immediateCaptured, closingControllerFrame = zoomController?.activeDynamicFrameBitmap,
        cachedHandoffFrame = cachedHandoffFrame, pausedCurrentFrame = pausedCurrentFrame, firstFramePoster = pageState.firstFramePoster,
        hasCommittedLiveFrame = hasCommittedLiveFrame, dragCaptureExhausted = dragCaptureExhausted,
        decoderCurrentPositionMs = liveDecoderPositionMs, staticCoverFallback = staticCoverFallback,
        playerHandoffFrame = pendingPlayerHandoff?.frameBitmap,
    )

    val hasRenderableDynamicFrame = pageState.isDecoderFirstFrameLive || activeFrozenFrame != null
    val blendBaseForController = when {
        pageState.transition.phase == AnimatedArtworkTransitionPhase.PLAYING -> 1f
        isInFlightOrDragging -> pageState.snapshot.backgroundBlendProgress
        shouldRenderDynamicLayer -> 1f
        else -> 0f
    }
    val publishedBlend = resolvePublishedDynamicArtworkBlend(
        stageClearedOffScreen, pageState.isCachedHit, hasRenderableDynamicFrame, isOpening, blendBaseForController,
    )
    SyncAnimatedArtworkFluidTelemetry(
        ActiveBackdropOwner.ALBUM, albumKey, resolveAnimatedBackdropSeedArgb(pageState.edgeSample, meltSpec?.stableBackdropColor),
        pageState.edgeSample?.isAchromatic ?: false, shouldRenderDynamicLayer && !stageClearedOffScreen && !nowPlayingExpanded,
    )

    SideEffect {
        if (shouldMountLiveTexture && !hasMountedLiveTexture) hasMountedLiveTexture = true
        if (pendingPlayerHandoff != null) {
            pausedCurrentFrame = pendingPlayerHandoff.frameBitmap; hasFreshPausedFrame = true; dragCaptureExhausted = false
            lastConsumedPlayerHandoffGen = pendingPlayerHandoff.generation
            if (albumKey != null) runtime.liveHandoff.cacheCapturedFrame(albumKey, pendingPlayerHandoff.frameBitmap)
            recordAlbumHandoffAdoptedEvent()
        } else if (immediateCaptured != null) {
            pausedCurrentFrame = immediateCaptured; hasFreshPausedFrame = true; dragCaptureExhausted = false
            if (albumKey != null) runtime.liveHandoff.cacheCapturedFrame(albumKey, immediateCaptured)
        } else if (cachedHandoffFrame != null && pausedCurrentFrame == null) pausedCurrentFrame = cachedHandoffFrame
        if (pageState.isDecoderActivelyDecoding && !isDragging && !isClosing && !nowPlayingExpanded) hasFreshPausedFrame = false
        prevDecoderLive[0] = pageState.isDecoderFirstFrameLive; prevNowPlayingExpanded[0] = nowPlayingExpanded
        prevIsDragging[0] = isDragging; prevIsClosing[0] = isClosing
        if (albumKey != null && hasRenderableDynamicFrame && !isClosing) {
            val liveDecoder = pageState.isDecoderFirstFrameLive; val fallbackFrame = activeFrozenFrame
            runtime.liveHandoff.register(
                liveHandoffToken, albumKey, currentMediaUrl,
                {
                    if (liveDecoder && !stageClearedOffScreen && stageHandle.hasCommittedLiveFrame) captureLiveTextureNow(MORPH_FROZEN_FRAME_MAX_DIM_PX) ?: fallbackFrame
                    else fallbackFrame
                },
                pageState.edgeSample, pageState.edgeMargins, pageState.videoAspectRatio,
            )
        } else runtime.liveHandoff.unregister(liveHandoffToken)
        if (zoomController != null) {
            captureRegistrationToken[0] = stablePreTransitionCapture; zoomController.activeDynamicLiveFrameCapture = stablePreTransitionCapture
            resumeRegistrationToken[0] = stableResumeAfterPredictiveBackCancel; zoomController.activeDynamicResumeAfterPredictiveBackCancel = stableResumeAfterPredictiveBackCancel
            if (stageClearedOffScreen) {
                zoomController.activeDynamicArtworkProgress = 0f; zoomController.activeDynamicBackdropColor = null
                zoomController.activeDynamicFrameBitmap = null; zoomController.activeDynamicEdgeMargins = VideoEdgeMargins()
            } else {
                zoomController.activeDynamicArtworkProgress = publishedBlend
                zoomController.activeDynamicBackdropColor = if (publishedBlend > 0.002f) meltSpec?.stableBackdropColor else null
                zoomController.activeDynamicEdgeMargins = if (publishedBlend > 0.002f) pageState.edgeMargins else VideoEdgeMargins()
                if (publishedBlend > 0.02f && (isInFlightOrDragging || pageState.isCachedHit || immediateCaptured != null || pendingPlayerHandoff != null)) {
                    val resolved = pendingPlayerHandoff?.frameBitmap ?: immediateCaptured ?: when {
                        isOpening -> pageState.firstFramePoster
                        hasFreshPausedFrame && pausedCurrentFrame != null -> pausedCurrentFrame
                        else -> zoomController.activeDynamicFrameBitmap ?: activeFrozenFrame ?: pageState.firstFramePoster ?: staticCoverFallback
                    }
                    if (resolved != null && zoomController.activeDynamicFrameBitmap !== resolved) zoomController.activeDynamicFrameBitmap = resolved
                }
            }
        }
    }

    val frozenDissolveAnim = remember(requestKey) { Animatable(if (shouldShowFrozenFrame) 1f else 0f) }
    val isFrozenDissolveVisible by remember(frozenDissolveAnim) {
        derivedStateOf { frozenDissolveAnim.value > AnimatedArtworkPlaybackGate.FROZEN_DISSOLVE_VISIBLE_EPSILON }
    }
    LaunchedEffect(requestKey, shouldShowFrozenFrame, reduceMotion, pageState.playStartMode) {
        if (shouldShowFrozenFrame) frozenDissolveAnim.snapTo(1f)
        else if (reduceMotion) frozenDissolveAnim.snapTo(0f)
        else if (frozenDissolveAnim.value > AnimatedArtworkPlaybackGate.FROZEN_DISSOLVE_VISIBLE_EPSILON) {
            frozenDissolveAnim.animateTo(0f, tween(AnimatedArtworkPlaybackGate.dissolveDurationMs(pageState.playStartMode), easing = FastOutSlowInEasing))
        }
    }

    val coldBloomClipPath = remember { Path() }
    val containerClipModifier = Modifier.drawWithContent {
        val m = if (!pageState.isCachedHit) computeColdBloomClipMetrics(false, pageState.handoffProgressProvider(), heroStageHeightPx, viewportHeightPx, this.density) else null
        if (m != null && m.shouldClip) {
            val h = m.bottomPx.coerceIn(1f, size.height.coerceAtLeast(1f)); val r = m.bottomCornerRadiusPx.coerceIn(0f, minOf(size.width, h) * 0.5f)
            coldBloomClipPath.rewind(); coldBloomClipPath.addRoundRect(RoundRect(0f, 0f, size.width, h, CornerRadius.Zero, CornerRadius.Zero, CornerRadius(r, r), CornerRadius(r, r)))
            clipPath(coldBloomClipPath) { this@drawWithContent.drawContent() }
        } else clipRect { this@drawWithContent.drawContent() }
    }
    stageHandle.backdropStaticFallbackBitmap = activeFrozenFrame ?: pausedCurrentFrame ?: pageState.firstFramePoster ?: staticCoverFallback

    Box(modifier = modifier.fillMaxSize().then(containerClipModifier)) {
        val stageTransformModifier = Modifier.fillMaxWidth().height(heroStageHeight).align(Alignment.TopCenter).offset {
            IntOffset(0, -computeAlbumDetailStageScrollTranslationPx(scrollOffsetPxProvider(), heroStageHeightPx).roundToInt())
        }
        val frozenFrameToRender = activeFrozenFrame?.takeIf { shouldRenderDynamicLayer && (shouldShowFrozenFrame || isFrozenDissolveVisible) }
        val clearedOffScreenNow: () -> Boolean = { isAlbumDetailStageClearedOffScreen(scrollOffsetPxProvider(), heroStageHeightPx) }
        if (shouldMountLiveTexture) {
            AnimatedArtworkTextureLayer(
                runtime = runtime, owner = AnimatedArtworkOwner.ALBUM, videoAspectRatio = pageState.videoAspectRatio,
                featherBottomFraction = AnimatedArtworkEdgeSampler.ALBUM_DETAIL_FEATHER_BOTTOM_FRACTION, edgeMargins = pageState.edgeMargins,
                alphaProvider = { if (clearedOffScreenNow()) 0f else pageState.snapshot.dynamicArtworkAlpha },
                frozenBitmap = frozenFrameToRender, liveVisibleProvider = { !shouldShowFrozenFrame },
                frozenOverlayAlphaProvider = {
                    AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha(shouldShowFrozenFrame, frozenDissolveAnim.value, 1f, isHidden = clearedOffScreenNow())
                },
                stageHandle = stageHandle, mediaKey = requestKey, renderEffectEnabled = !disableStageRenderForClose,
                suppressDrawProvider = { isStageRenderDisabledForClose(clearedOffScreenNow()) },
                directOpaqueBackingArgb = meltSpec?.stableBackdropColor?.toArgb(), modifier = stageTransformModifier,
            )
        } else if (frozenFrameToRender != null && !disableStageRenderForClose) {
            AnimatedArtworkFeatheredFrozenFrame(
                bitmap = frozenFrameToRender, featherBottomFraction = AnimatedArtworkEdgeSampler.ALBUM_DETAIL_FEATHER_BOTTOM_FRACTION,
                alphaProvider = { if (clearedOffScreenNow()) 0f else pageState.snapshot.dynamicArtworkAlpha },
                edgeMargins = pageState.edgeMargins, videoAspectRatio = pageState.videoAspectRatio,
                backingColor = meltSpec?.stableBackdropColor, modifier = stageTransformModifier,
            )
        }
        if (meltSpec != null && shouldRenderDynamicLayer) {
            AnimatedArtworkMeltGradientCanvas(
                centerStops = meltSpec.centerStops, leftStops = meltSpec.leftSideStops, rightStops = meltSpec.rightSideStops,
                hasHorizontalHueSplit = meltSpec.hasHorizontalHueSplit, alphaProvider = { pageState.snapshot.backgroundBlendProgress },
                scrollOffsetPxProvider = scrollOffsetPxProvider,
                splitGlowAlphaMultiplierProvider = { computeAlbumDetailStageAccentVisibility(scrollOffsetPxProvider(), heroStageHeightPx) },
                modifier = Modifier.fillMaxSize(),
            )
            AnimatedArtworkTopStatusBarScrim(
                topLuminance = pageState.edgeSample?.topLuminance ?: 0f,
                alphaProvider = { pageState.snapshot.backgroundBlendProgress * computeAlbumDetailStageAccentVisibility(scrollOffsetPxProvider(), heroStageHeightPx) },
                tintColor = pageState.edgeSample?.let(AnimatedArtworkEdgeSampler::deriveTopScrimColor) ?: Color(0xFF1F1F1F),
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

/** Pixel-aligned tall-card dynamic backdrop rendered inside `AlbumZoomTransitionHost`'s clipped `containerRect`. */
@Composable
internal fun AlbumZoomDynamicTallCardBackdrop(
    frameBitmap: ImageBitmap, edgeMargins: VideoEdgeMargins, backingColor: Color, fullHeight: Dp,
    viewportAspect: Float, frameProvider: () -> JellyZoomFrame, frameAlphaProvider: () -> Float,
    includeBacking: Boolean, modifier: Modifier = Modifier, meltOverlayAlphaProvider: () -> Float = { 1f },
) {
    val frameAspect = remember(frameBitmap) { if (frameBitmap.height > 0) frameBitmap.width.toFloat() / frameBitmap.height.toFloat() else 1f }
    val stageFraction = remember(frameAspect, viewportAspect) { AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(frameAspect, viewportAspect, isNowPlaying = false) }
    val meltStops = remember(backingColor, stageFraction) { AnimatedArtworkEdgeSampler.buildAlbumStops(backingColor, stageFraction = stageFraction) }
    val stageHeight = fullHeight * stageFraction
    Box(modifier = modifier.fillMaxSize().clipToBounds()) {
        Box(modifier = Modifier.fillMaxSize().graphicsLayer {
            val frame = frameProvider()
            if (!frame.clipContainer) { translationX = 0f; translationY = 0f; scaleX = 1f; scaleY = 1f }
            else {
                val effectiveScale = frame.contentScale * frame.contentZoom
                transformOrigin = TransformOrigin(0.5f, 0f)
                translationX = frame.containerRect.center.x - size.width * 0.5f; translationY = frame.containerRect.top
                scaleX = effectiveScale; scaleY = effectiveScale
            }
        }) {
            if (includeBacking) {
                Box(Modifier.fillMaxSize().drawBehind {
                    val a = frameAlphaProvider().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
                    if (a <= 0.001f) return@drawBehind
                    val stageBottomPx = stageHeight.roundToPx().toFloat().coerceIn(0f, size.height)
                    val remH = size.height - stageBottomPx
                    if (remH > 0.5f) drawRect(color = backingColor, topLeft = Offset(0f, stageBottomPx), size = Size(size.width, remH), alpha = a)
                })
            }
            AnimatedArtworkFeatheredFrozenFrame(
                bitmap = frameBitmap, featherBottomFraction = AnimatedArtworkEdgeSampler.ALBUM_DETAIL_FEATHER_BOTTOM_FRACTION,
                alphaProvider = frameAlphaProvider, edgeMargins = edgeMargins, videoAspectRatio = frameAspect,
                backingColor = if (includeBacking) backingColor else null,
                modifier = Modifier.fillMaxWidth().height(stageHeight).align(Alignment.TopCenter),
            )
            AnimatedArtworkMeltGradientCanvas(
                centerStops = meltStops, leftStops = meltStops, rightStops = meltStops,
                hasHorizontalHueSplit = false, alphaProvider = meltOverlayAlphaProvider, modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
