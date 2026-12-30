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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkFeatheredFrozenFrame
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkMeltGradientCanvas
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.components.NowPlayingBaseMeltCanvas
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.miniplayer.MiniPlayerMorphDirection
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.ui.player.NowPlayingSubViewCoverShadowMath
import kotlinx.coroutines.delay
import ui.feice.mochi.anim.mochiReduceMotion

/**
 * Shared frame and layout anchor holder bridging [NowPlayingAnimatedArtworkBackdropLayer] and
 * [NowPlayingAnimatedSubViewMorphOverlay]. Retains the latest captured live `TextureView` frame
 * keyed by `requestKey` for seamless Pause/Resume, lock/unlock recovery, and sub-view morphing
 * while preserving [heroArtworkRect] across song skips.
 */
@Stable
internal class NowPlayingAnimatedFrameHolder {
    private var frozenFrameState by mutableStateOf<ImageBitmap?>(null)
    private var frozenFrameKeyState by mutableStateOf<String?>(null)
    @Volatile private var stagedFrame: ImageBitmap? = null
    @Volatile private var stagedFrameKey: String? = null
    var needsFrozenFallbackUntilLiveDecode: Boolean by mutableStateOf(false)
    var heroArtworkRect: Rect? by mutableStateOf(null)

    fun frameFor(requestKey: String?): ImageBitmap? {
        if (requestKey == null) return null
        if (stagedFrameKey == requestKey && stagedFrame != null) return stagedFrame
        return if (frozenFrameKeyState == requestKey) frozenFrameState else null
    }

    fun stageFrame(requestKey: String?, bitmap: ImageBitmap?) {
        stagedFrameKey = if (bitmap != null) requestKey else null
        stagedFrame = bitmap
    }

    fun commitFrame(requestKey: String?, bitmap: ImageBitmap?) {
        stageFrame(requestKey, bitmap)
        frozenFrameKeyState = if (bitmap != null) requestKey else null
        frozenFrameState = bitmap
    }

    fun clearFrame() {
        stagedFrameKey = null
        stagedFrame = null
        frozenFrameKeyState = null
        frozenFrameState = null
        needsFrozenFallbackUntilLiveDecode = false
    }
}

@Immutable
internal data class NowPlayingAnimatedArtworkBinding(
    val runtime: AnimatedArtworkRuntime?,
    val pageState: AnimatedArtworkPageState,
    val frameHolder: NowPlayingAnimatedFrameHolder,
    val album: Album? = null,
    val songs: List<Song> = emptyList(),
)

@Immutable
internal data class NowPlayingSheetMorphLifecycle(val isSheetVisible: Boolean, val morphDirection: MiniPlayerMorphDirection)

internal val LocalNowPlayingSheetMorphLifecycle = compositionLocalOf<NowPlayingSheetMorphLifecycle?> { null }

@Immutable
internal data class NowPlayingAnimatedArtworkLifecyclePolicy(
    val claimNowPlayingExpanded: Boolean, val isArtworkSurfaceVisible: Boolean, val isCollapsing: Boolean,
    val pageTransitionSettled: Boolean, val preserveActivePlaybackDuringTransition: Boolean,
)

/**
 * Pure lifecycle policy for [rememberNowPlayingAnimatedArtworkState]:
 * - Keeps `claimNowPlayingExpanded` & `isArtworkSurfaceVisible` true through the full `COLLAPSING`
 *   flight (including past `p = 0.50f`) so blocking `releaseOwner(PLAYER)` never runs mid-animation.
 * - Marks `isCollapsing = true` on `!isMorphSettled && morphDirection == COLLAPSING`, routing
 *   `rememberAnimatedArtworkPageState(isExiting = true)` to lightweight non-blocking `pauseOwner`
 *   while preserving the rendered visual frame (`preserveVisualOnPause = true`).
 */
internal fun resolveNowPlayingAnimatedArtworkLifecycle(
    isExpanded: Boolean, isMorphSettled: Boolean, isSheetVisible: Boolean,
    morphDirection: MiniPlayerMorphDirection, isWideLayout: Boolean = false, isPortraitSubViewMorphing: Boolean = false,
): NowPlayingAnimatedArtworkLifecyclePolicy {
    val isCollapsing = isSheetVisible && !isMorphSettled && morphDirection == MiniPlayerMorphDirection.COLLAPSING
    val effectiveVisible = isExpanded || isCollapsing
    return NowPlayingAnimatedArtworkLifecyclePolicy(
        claimNowPlayingExpanded = isSheetVisible || isExpanded, isArtworkSurfaceVisible = effectiveVisible,
        isCollapsing = isCollapsing,
        pageTransitionSettled = isExpanded && isMorphSettled && (isWideLayout || !isPortraitSubViewMorphing),
        preserveActivePlaybackDuringTransition = effectiveVisible,
    )
}

/**
 * Full-screen Now Playing animated artwork state coordinator:
 * - Claims exclusive foreground ownership across expand, settled rest, and collapse flight,
 *   deferring blocking `releaseOwner(PLAYER)` strictly to post-landing unmount.
 * - On collapse start (`!isMorphSettled && morphDirection == COLLAPSING`), triggers only a
 *   lightweight non-blocking `pauseOwner(PLAYER, ...)` while preserving visual state (`preserveVisualOnPause`).
 * - Starts warm-cached tracks on Frame 0 at full-bleed while gating cold entries until settled.
 */
@Composable
internal fun rememberNowPlayingAnimatedArtworkState(
    currentSong: Song?, staticBitmap: Bitmap?, isExpanded: Boolean, isMorphSettled: Boolean,
    isAudioPlaying: Boolean, isSubViewBlocking: Boolean, isWideLayout: Boolean = false,
    detailProgress: Animatable<Float, AnimationVector1D>? = null,
    isSheetVisible: Boolean = LocalNowPlayingSheetMorphLifecycle.current?.isSheetVisible ?: isExpanded,
    morphDirection: MiniPlayerMorphDirection = LocalNowPlayingSheetMorphLifecycle.current?.morphDirection ?: MiniPlayerMorphDirection.EXPANDING,
): NowPlayingAnimatedArtworkBinding {
    val runtime = rememberAnimatedArtworkRuntime()
    val frameHolder = remember { NowPlayingAnimatedFrameHolder() }
    val isPortraitSubViewMorphing by remember(detailProgress, isWideLayout) {
        derivedStateOf { !isWideLayout && detailProgress != null && detailProgress.value >= NowPlayingSubViewCoverShadowMath.MORPH_HANDOFF_EPSILON }
    }
    val lifecycle = resolveNowPlayingAnimatedArtworkLifecycle(
        isExpanded = isExpanded, isMorphSettled = isMorphSettled, isSheetVisible = isSheetVisible,
        morphDirection = morphDirection, isWideLayout = isWideLayout, isPortraitSubViewMorphing = isPortraitSubViewMorphing,
    )
    LaunchedEffect(runtime, lifecycle.claimNowPlayingExpanded) { runtime?.setNowPlayingExpanded(lifecycle.claimNowPlayingExpanded) }
    DisposableEffect(runtime) { onDispose { runtime?.setNowPlayingExpanded(false) } }

    val syntheticAlbum = remember(currentSong?.serverId, currentSong?.albumId, currentSong?.albumTitle, currentSong?.coverArtId, currentSong?.id) {
        currentSong?.let { song ->
            Album(
                id = song.albumId?.takeIf { it.isNotBlank() } ?: song.id, serverId = song.serverId,
                title = song.albumTitle?.takeIf { it.isNotBlank() } ?: song.title, displayArtist = song.displayArtist,
                artistId = song.artistId, coverArtId = song.coverArtId, year = song.year, sourcePayloadJson = song.sourcePayloadJson,
            )
        }
    }
    val songsList = remember(currentSong) { listOfNotNull(currentSong) }

    val state = rememberAnimatedArtworkPageState(
        runtime = runtime, owner = AnimatedArtworkOwner.PLAYER, album = syntheticAlbum, songs = songsList,
        staticBitmap = staticBitmap, pageTransitionSettled = lifecycle.pageTransitionSettled,
        isVisible = lifecycle.isArtworkSurfaceVisible, isAudioPlaying = isAudioPlaying,
        isSubViewBlocking = isSubViewBlocking,
        preserveActivePlaybackDuringTransition = lifecycle.preserveActivePlaybackDuringTransition,
        isExiting = lifecycle.isCollapsing,
    )
    DisposableEffect(state.transition.requestKey) { onDispose { frameHolder.clearFrame() } }
    return NowPlayingAnimatedArtworkBinding(runtime, state, frameHolder, syntheticAlbum, songsList)
}

internal const val STEADY_STATE_FRAME_REFRESH_INTERVAL_MS: Long = 2_000L
internal const val FROZEN_TO_LIVE_DISSOLVE_DURATION_MS: Int = 90
internal const val FROZEN_DISSOLVE_VISIBLE_EPSILON: Float = 0.002f

internal fun shouldRunDeferredNowPlayingWarmCapture(
    isMorphSettled: Boolean,
    isDecoderFirstFrameLive: Boolean,
): Boolean = isMorphSettled && isDecoderFirstFrameLive

/**
 * Gates synchronous main-thread `TextureView.getBitmap()` capture during composition.
 * Strictly forbids synchronous GPU readback on sub-view entry (`enteringSubView`) or while
 * a sub-view is blocking (`isSubViewBlocking`), preferring zero-overhead reuse of the
 * steady-state pre-staged [NowPlayingAnimatedFrameHolder] frame or cached poster bitmap.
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

/**
 * Computes the frozen-frame overlay alpha during D4.2 frozen -> live TextureView cross-dissolve.
 * Keeps total opacity at 100% over the live TextureView underneath with zero transparency dip.
 */
internal fun computeFrozenToLiveOverlayAlpha(
    shouldShowFrozenFrame: Boolean, dissolveProgress: Float,
    dynamicArtworkAlpha: Float, isHiddenForSubView: Boolean,
): Float {
    if (isHiddenForSubView) return 0f
    val baseAlpha = if (dynamicArtworkAlpha.isFinite()) dynamicArtworkAlpha.coerceIn(0f, 1f) else 0f
    val dissolve = when {
        shouldShowFrozenFrame -> 1f
        dissolveProgress.isFinite() -> dissolveProgress.coerceIn(0f, 1f)
        else -> 0f
    }
    return (baseAlpha * dissolve).coerceIn(0f, 1f)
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
) {
    val runtime = binding.runtime
    val pageState = binding.pageState
    val frameHolder = binding.frameHolder
    if (runtime == null || !pageState.transition.hasAsset) return
    val requestKey = pageState.transition.requestKey
    val rootView = LocalView.current
    val reduceMotion = mochiReduceMotion()
    var layerWindowBounds by remember { mutableStateOf<Rect?>(null) }

    // Seed Frame 0 from an active AlbumDetail live frame for the same album/song to cover
    // the ~1 VSync surface hot-swap with zero black flash.
    val albumKey = binding.album?.let(::buildAnimatedArtworkAlbumKey)
        ?: requestKey?.removeSuffix(":${AnimatedArtworkOwner.PLAYER.wireKey}")
    val liveHandoffSeed = remember(runtime, requestKey, albumKey, pageState.spec?.preferredVideoUrl(preferTall = true)) {
        if (requestKey == null || frameHolder.frameFor(requestKey) != null) null
        else runtime.liveHandoff.peekFor(
            albumKey = albumKey,
            mediaUrl = pageState.spec?.preferredVideoUrl(preferTall = true),
            captureFrame = true,
        )
    }
    if (requestKey != null && liveHandoffSeed?.frameBitmap != null && frameHolder.frameFor(requestKey) == null) {
        frameHolder.stageFrame(requestKey, liveHandoffSeed.frameBitmap)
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
    var warmRecordedForKey by remember(requestKey) { mutableStateOf(false) }

    fun captureLiveTextureNow(): ImageBitmap? =
        captureTopmostVisibleTextureFrame(rootView, layerWindowBounds, effectiveVideoAspectRatio)

    fun isRestingArtworkHiddenForSubView(): Boolean {
        if (isWideLayout) return false
        val dp = detailProgressProvider().coerceIn(0f, 1f)
        val canMorph = hasCompactRectProvider()
        return (canMorph && NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(dp)) ||
            dp >= 1f - NowPlayingSubViewCoverShadowMath.MORPH_HANDOFF_EPSILON
    }

    // Defer main-thread GPU readback and warm disk persistence strictly until the expand morph
    // settles and ExoPlayer has composited its first live frame, then analyze the real 3:4 video
    // bottom edge off-main and refresh pageState.edgeSample immediately.
    LaunchedEffect(requestKey, isMorphSettled, pageState.isDecoderFirstFrameLive, pageState.videoAspectRatio != null, layerWindowBounds != null) {
        if (!shouldRunDeferredNowPlayingWarmCapture(isMorphSettled, pageState.isDecoderFirstFrameLive)) return@LaunchedEffect
        withFrameNanos { }
        val captured = frameHolder.frameFor(requestKey)
            ?: captureLiveTextureNow()?.also { frameHolder.commitFrame(requestKey, it) }
        val album = binding.album
        val spec = pageState.spec
        val needsWarmRecord = shouldRecordNowPlayingWarmArtwork(
            warmRecordedForKey, pageState.isCachedHit, pageState.cachedPosterBitmap != null,
            pageState.edgeSample != null, warmVideoAspectRatio, pageState.videoAspectRatio,
        )
        if (captured != null && album != null && spec != null && needsWarmRecord) {
            val analysis = runtime.recordWarmArtwork(
                album = album, songs = binding.songs, spec = spec, capturedImageBitmap = captured,
                videoAspectRatio = effectiveVideoAspectRatio, edgeSample = null,
            )
            warmRecordedForKey = true
            pageState.onVideoArtworkAnalyzed(analysis)
        }
    }

    // Keep a fresh non-state-invalidating staged frame ready during active steady-state playback
    // so tapping Lyrics/Queue reuses it at 0ms without blocking composition on TextureView.getBitmap().
    LaunchedEffect(
        requestKey, isMorphSettled, pageState.isDecoderFirstFrameLive,
        pageState.isDecoderActivelyDecoding, isAudioPlaying, isSubViewBlocking, layerWindowBounds != null,
    ) {
        if (!shouldRunDeferredNowPlayingWarmCapture(isMorphSettled, pageState.isDecoderFirstFrameLive) ||
            !pageState.isDecoderActivelyDecoding || !isAudioPlaying || isSubViewBlocking || layerWindowBounds == null
        ) return@LaunchedEffect
        while (true) {
            delay(STEADY_STATE_FRAME_REFRESH_INTERVAL_MS)
            if (!isRestingArtworkHiddenForSubView() &&
                detailProgressProvider() <= NowPlayingSubViewCoverShadowMath.MORPH_HANDOFF_EPSILON
            ) {
                captureLiveTextureNow()?.let { frameHolder.stageFrame(requestKey, it) }
            }
        }
    }

    val enteringPause = prevAudioPlaying[0] && !isAudioPlaying
    val enteringSubView = !prevSubViewBlocking[0] && isSubViewBlocking
    val justLostLiveDecoder = prevDecoderLive[0] && !pageState.isDecoderFirstFrameLive
    val needsImmediateCapture = shouldCaptureLiveTextureSynchronously(
        isMorphSettled, shouldRenderDynamicLayer, enteringPause, enteringSubView, isSubViewBlocking,
        justLostLiveDecoder, pageState.isDecoderFirstFrameLive, prevDecoderLive[0], frameHolder.frameFor(requestKey) != null,
    )
    val immediateCaptured = if (needsImmediateCapture) captureLiveTextureNow() else null
    if (immediateCaptured != null) frameHolder.stageFrame(requestKey, immediateCaptured)
    val activeFrozenFrame = immediateCaptured ?: frameHolder.frameFor(requestKey) ?: pageState.cachedPosterBitmap

    SideEffect {
        if (immediateCaptured != null) {
            frameHolder.commitFrame(requestKey, immediateCaptured)
        } else if (requestKey != null && liveHandoffSeed != null) {
            if (liveHandoffSeed.frameBitmap != null && frameHolder.frameFor(requestKey) === liveHandoffSeed.frameBitmap) {
                frameHolder.commitFrame(requestKey, liveHandoffSeed.frameBitmap)
            }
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
        if (!pageState.isDecoderFirstFrameLive) frameHolder.needsFrozenFallbackUntilLiveDecode = true
        else if (pageState.isDecoderActivelyDecoding) frameHolder.needsFrozenFallbackUntilLiveDecode = false
        prevDecoderLive[0] = pageState.isDecoderFirstFrameLive
        prevAudioPlaying[0] = isAudioPlaying
        prevSubViewBlocking[0] = isSubViewBlocking
    }
    BindNowPlayingPlayerHandoff(
        runtime, albumKey, requestKey, binding, activeFrozenFrame, effectiveVideoAspectRatio,
        isActive = shouldRenderDynamicLayer && (activeFrozenFrame != null || pageState.isDecoderFirstFrameLive),
    )

    val shouldShowFrozenFrame = activeFrozenFrame != null && shouldRenderDynamicLayer &&
        (!pageState.isDecoderFirstFrameLive || frameHolder.needsFrozenFallbackUntilLiveDecode)

    // D4.2: Smooth ~90ms dissolve from frozenFrame -> live TextureView on Controls settle
    // (draw-phase only via alphaProvider; snaps immediately when reduceMotion is active).
    val frozenDissolveAnim = remember(requestKey) { Animatable(if (shouldShowFrozenFrame) 1f else 0f) }
    val isFrozenDissolveVisible by remember(frozenDissolveAnim) { derivedStateOf { frozenDissolveAnim.value > FROZEN_DISSOLVE_VISIBLE_EPSILON } }
    LaunchedEffect(requestKey, shouldShowFrozenFrame, reduceMotion) {
        if (shouldShowFrozenFrame) frozenDissolveAnim.snapTo(1f)
        else if (reduceMotion) frozenDissolveAnim.snapTo(0f)
        else if (frozenDissolveAnim.value > FROZEN_DISSOLVE_VISIBLE_EPSILON) {
            frozenDissolveAnim.animateTo(0f, tween(FROZEN_TO_LIVE_DISSOLVE_DURATION_MS, easing = FastOutSlowInEasing))
        }
    }

    // Hide base melt, top melt, and frozen frame atomically once sub-view tall-card morph owns
    // the frame so pure FluidArtworkBackground reveals immediately on Frame 1 with zero top slab.
    val meltAlphaProvider: () -> Float = {
        if (isRestingArtworkHiddenForSubView()) 0f
        else AnimatedArtworkTransitionMath.computeNowPlayingSubViewMeltAlpha(
            detailProgress = if (isWideLayout) 0f else detailProgressProvider().coerceIn(0f, 1f),
            dynamicBlend = pageState.handoffProgressProvider(),
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onGloballyPositioned { coords -> if (coords.isAttached) layerWindowBounds = coords.boundsInWindow() },
    ) {
        val viewportAspect = if (maxHeight.value > 1f) maxWidth.value / maxHeight.value else 0.45f
        val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(
            videoAspectRatio = effectiveVideoAspectRatio,
            viewportAspectRatio = viewportAspect,
            isNowPlaying = true,
        )
        val meltSpec = remember(pageState.edgeSample, stageFraction, pageState.nowPlayingMeltSpec) {
            pageState.edgeSample?.let { AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(it, stageFraction = stageFraction) }
                ?: pageState.nowPlayingMeltSpec
        }
        val videoStageHeight = maxHeight * stageFraction

        if (meltSpec != null && shouldRenderDynamicLayer) {
            NowPlayingBaseMeltCanvas(
                meltSpec = meltSpec,
                stageFraction = stageFraction,
                alphaProvider = meltAlphaProvider,
                modifier = Modifier.fillMaxSize(),
            )
        }

        val stageTransformModifier = Modifier
            .fillMaxWidth()
            .height(videoStageHeight)
            .align(Alignment.TopCenter)
            .graphicsLayer {
                // Keep resting stage at exact 1.0f and cold bloom >= 1.0f anchored at top-center
                // so y = 0 and left/right edges never expose side gaps.
                transformOrigin = TransformOrigin(0.5f, 0f)
                val scale = if (pageState.isCachedHit) {
                    1f
                } else {
                    1f + 0.03f * (1f - pageState.snapshot.viewportExpandProgress)
                }
                scaleX = scale
                scaleY = scale
            }

        // Keep TextureView mounted at alpha = 0f during sub-view flight so SurfaceTexture stays
        // warm for instant return without re-creating the hardware surface.
        AnimatedArtworkTextureLayer(
            runtime = runtime,
            owner = AnimatedArtworkOwner.PLAYER,
            videoAspectRatio = effectiveVideoAspectRatio,
            featherBottomFraction = AnimatedArtworkEdgeSampler.NOW_PLAYING_FEATHER_BOTTOM_FRACTION,
            edgeMargins = pageState.edgeMargins,
            alphaProvider = {
                if (shouldShowFrozenFrame || isRestingArtworkHiddenForSubView()) {
                    0f
                } else {
                    pageState.snapshot.dynamicArtworkAlpha
                }
            },
            modifier = stageTransformModifier,
        )

        val frozenFrameToRender = activeFrozenFrame?.takeIf {
            shouldRenderDynamicLayer && (shouldShowFrozenFrame || isFrozenDissolveVisible)
        }
        if (frozenFrameToRender != null) {
            AnimatedArtworkFeatheredFrozenFrame(
                bitmap = frozenFrameToRender,
                featherBottomFraction = AnimatedArtworkEdgeSampler.NOW_PLAYING_FEATHER_BOTTOM_FRACTION,
                edgeMargins = pageState.edgeMargins,
                videoAspectRatio = effectiveVideoAspectRatio,
                alphaProvider = {
                    computeFrozenToLiveOverlayAlpha(
                        shouldShowFrozenFrame = shouldShowFrozenFrame,
                        dissolveProgress = frozenDissolveAnim.value,
                        dynamicArtworkAlpha = pageState.snapshot.dynamicArtworkAlpha,
                        isHiddenForSubView = isRestingArtworkHiddenForSubView(),
                    )
                },
                modifier = stageTransformModifier,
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
