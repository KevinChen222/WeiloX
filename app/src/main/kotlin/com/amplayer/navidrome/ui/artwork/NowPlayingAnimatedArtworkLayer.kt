package com.amplayer.navidrome.ui.artwork

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.NowPlayingMeltGradientSpec
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.ui.player.NowPlayingSubViewCoverShadowMath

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
    private var stagedFrame: ImageBitmap? = null
    private var stagedFrameKey: String? = null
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

/**
 * Full-screen Now Playing animated artwork state coordinator:
 * - Claims exclusive foreground ownership when expanded, immediately pausing occluded Album Detail.
 * - Starts warm-cached tracks on Frame 0 at full-bleed while gating uncached cold entries until
 *   `isExpanded && isMorphSettled` and portrait sub-view morph settles to `0f`.
 * - Preserves full-bleed dynamic visual framing across portrait sub-view morphs, drag-down
 *   collapse, and audio Pause while immediately stopping ExoPlayer (`activeDecoders = 0`).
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

    val state = rememberAnimatedArtworkPageState(
        runtime = runtime, owner = AnimatedArtworkOwner.PLAYER, album = syntheticAlbum, songs = songsList,
        staticBitmap = staticBitmap,
        pageTransitionSettled = isExpanded && isMorphSettled && (isWideLayout || !isPortraitSubViewMorphing),
        isVisible = isExpanded, isAudioPlaying = isAudioPlaying, isSubViewBlocking = isSubViewBlocking,
        preserveActivePlaybackDuringTransition = isExpanded,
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
) {
    val runtime = binding.runtime
    val pageState = binding.pageState
    val frameHolder = binding.frameHolder
    if (runtime == null || !pageState.transition.hasAsset) return
    val meltSpec = pageState.nowPlayingMeltSpec
    val requestKey = pageState.transition.requestKey
    val rootView = LocalView.current
    var layerWindowBounds by remember { mutableStateOf<Rect?>(null) }

    // Subscribe strictly to visibility threshold crossings so 120Hz handoff frames never recompose.
    val shouldRenderDynamicLayer by remember(pageState.handoffProgressProvider) {
        derivedStateOf {
            pageState.handoffProgressProvider() > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD
        }
    }

    val prevDecoderLive = remember(requestKey) { booleanArrayOf(false) }
    val prevAudioPlaying = remember(requestKey) { booleanArrayOf(isAudioPlaying) }
    val prevSubViewBlocking = remember(requestKey) { booleanArrayOf(isSubViewBlocking) }
    var warmRecordedForKey by remember(requestKey) { mutableStateOf(false) }

    fun captureLiveTextureNow(): ImageBitmap? =
        captureTopmostVisibleTextureFrame(rootView, layerWindowBounds, pageState.videoAspectRatio)

    // Warm-capture once after first live frame renders so pause/sub-view entry has a frame ready
    // on Frame 0, and persist poster + detected border trim off-main so even the first cold load
    // trims baked-in uniform top/bottom strips immediately.
    LaunchedEffect(requestKey, pageState.isDecoderFirstFrameLive, layerWindowBounds != null) {
        if (!pageState.isDecoderFirstFrameLive) return@LaunchedEffect
        // Wait one VSync after onRenderedFirstFrame so TextureView has composited frame 0.
        withFrameNanos { }
        val captured = frameHolder.frameFor(requestKey)
            ?: captureLiveTextureNow()?.also { frameHolder.commitFrame(requestKey, it) }
        val album = binding.album
        val spec = pageState.spec
        val needsWarmRecord = !warmRecordedForKey &&
            (!pageState.isCachedHit || pageState.cachedPosterBitmap == null || pageState.edgeSample == null)
        if (captured != null && album != null && spec != null && needsWarmRecord) {
            val detected = runtime.recordWarmArtwork(
                album = album, songs = binding.songs, spec = spec,
                capturedImageBitmap = captured, edgeSample = pageState.edgeSample,
            )
            warmRecordedForKey = true
            pageState.onEdgeMarginsDetected(detected)
        }
    }

    val enteringPause = prevAudioPlaying[0] && !isAudioPlaying
    val enteringSubView = !prevSubViewBlocking[0] && isSubViewBlocking
    val justLostLiveDecoder = prevDecoderLive[0] && !pageState.isDecoderFirstFrameLive
    val needsImmediateCapture = shouldRenderDynamicLayer && (
        ((enteringPause || enteringSubView) && (pageState.isDecoderFirstFrameLive || prevDecoderLive[0])) ||
            (justLostLiveDecoder && frameHolder.frameFor(requestKey) == null)
        )
    val immediateCaptured = if (needsImmediateCapture) captureLiveTextureNow() else null
    if (immediateCaptured != null) {
        frameHolder.stageFrame(requestKey, immediateCaptured)
    }
    val activeFrozenFrame = immediateCaptured
        ?: frameHolder.frameFor(requestKey)
        ?: pageState.cachedPosterBitmap

    SideEffect {
        if (immediateCaptured != null) {
            frameHolder.commitFrame(requestKey, immediateCaptured)
        }
        if (!pageState.isDecoderFirstFrameLive) {
            frameHolder.needsFrozenFallbackUntilLiveDecode = true
        } else if (pageState.isDecoderActivelyDecoding) {
            frameHolder.needsFrozenFallbackUntilLiveDecode = false
        }
        prevDecoderLive[0] = pageState.isDecoderFirstFrameLive
        prevAudioPlaying[0] = isAudioPlaying
        prevSubViewBlocking[0] = isSubViewBlocking
    }

    val shouldShowFrozenFrame = activeFrozenFrame != null &&
        shouldRenderDynamicLayer &&
        (!pageState.isDecoderFirstFrameLive || frameHolder.needsFrozenFallbackUntilLiveDecode)

    fun isRestingArtworkHiddenForSubView(): Boolean {
        if (isWideLayout) return false
        val dp = detailProgressProvider().coerceIn(0f, 1f)
        val canMorph = hasCompactRectProvider()
        return (canMorph && NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(dp)) ||
            dp >= 1f - NowPlayingSubViewCoverShadowMath.MORPH_HANDOFF_EPSILON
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
            .clipToBounds()
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    layerWindowBounds = coords.boundsInWindow()
                }
            },
    ) {
        val viewportAspect = if (maxHeight.value > 1f) maxWidth.value / maxHeight.value else 0.45f
        val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(
            videoAspectRatio = pageState.videoAspectRatio,
            viewportAspectRatio = viewportAspect,
            isNowPlaying = true,
        )
        val videoStageHeight = maxHeight * stageFraction

        if (meltSpec != null && shouldRenderDynamicLayer) {
            NowPlayingBaseMeltCanvas(
                meltSpec = meltSpec,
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
            videoAspectRatio = pageState.videoAspectRatio,
            featherBottomFraction = AnimatedArtworkEdgeSampler.FEATHER_BOTTOM_FRACTION,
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

        val frozenFrameToRender = activeFrozenFrame?.takeIf { shouldShowFrozenFrame }
        if (frozenFrameToRender != null) {
            AnimatedArtworkFeatheredFrozenFrame(
                bitmap = frozenFrameToRender,
                featherBottomFraction = AnimatedArtworkEdgeSampler.FEATHER_BOTTOM_FRACTION,
                edgeMargins = pageState.edgeMargins,
                alphaProvider = { if (isRestingArtworkHiddenForSubView()) 0f else pageState.snapshot.dynamicArtworkAlpha },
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

/**
 * Zero-allocation base edge-melt backdrop mounted behind the feathered artwork stage in both
 * [NowPlayingAnimatedArtworkBackdropLayer] and [NowPlayingAnimatedSubViewMorphOverlay] so the
 * resting backdrop and shrinking tall card match bit-for-bit on handoff.
 */
@Composable
internal fun NowPlayingBaseMeltCanvas(
    meltSpec: NowPlayingMeltGradientSpec,
    alphaProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val baseStops = remember(meltSpec) {
        arrayOf(
            0.00f to meltSpec.midBridgeColor,
            0.46f to meltSpec.midBridgeColor,
            0.78f to meltSpec.bottomAnchorColor,
            1.00f to meltSpec.bottomAnchorColor,
        )
    }
    Spacer(
        modifier = modifier
            .graphicsLayer { alpha = alphaProvider().coerceIn(0f, 1f) }
            .drawWithCache {
                val baseBrush = if (size.width > 1f && size.height > 1f) {
                    Brush.verticalGradient(colorStops = baseStops, startY = 0f, endY = size.height)
                } else {
                    null
                }
                val glowRadius = maxOf(size.width * 0.90f, size.height * 0.52f)
                val centerY = size.height * 0.68f
                val leftGlow = if (meltSpec.hasHorizontalHueSplit && size.width > 1f && size.height > 1f) {
                    Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to meltSpec.leftBottomColor.copy(alpha = 0.52f),
                            0.55f to meltSpec.leftBottomColor.copy(alpha = 0.20f),
                            1.00f to Color.Transparent,
                        ),
                        center = Offset(0f, centerY),
                        radius = glowRadius,
                    )
                } else {
                    null
                }
                val rightGlow = if (meltSpec.hasHorizontalHueSplit && size.width > 1f && size.height > 1f) {
                    Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to meltSpec.rightBottomColor.copy(alpha = 0.52f),
                            0.55f to meltSpec.rightBottomColor.copy(alpha = 0.20f),
                            1.00f to Color.Transparent,
                        ),
                        center = Offset(size.width, centerY),
                        radius = glowRadius,
                    )
                } else {
                    null
                }
                onDrawBehind {
                    if (baseBrush != null) drawRect(brush = baseBrush)
                    if (leftGlow != null) drawRect(brush = leftGlow)
                    if (rightGlow != null) drawRect(brush = rightGlow)
                }
            },
    )
}
