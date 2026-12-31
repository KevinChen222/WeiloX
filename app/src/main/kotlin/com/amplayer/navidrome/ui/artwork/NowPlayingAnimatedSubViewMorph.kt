package com.amplayer.navidrome.ui.artwork

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkFeatheredFrozenFrame
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkMeltGradientCanvas
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTallCardMorphMath
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.components.NowPlayingBaseMeltCanvas
import com.amplayer.navidrome.core.designsystem.components.TallCardMorphDirection
import com.amplayer.navidrome.core.designsystem.components.TallCardMorphFrame
import com.amplayer.navidrome.core.designsystem.components.TallCardMorphProfile
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.LocalNowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.cover.NowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.cachedHeroPreview
import com.amplayer.navidrome.core.designsystem.cover.rememberLiveNowPlayingCoverPainter
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerHeroArtworkVisibleProvider
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.PlayerSheetMotionMath
import com.amplayer.navidrome.ui.player.NowPlayingSubViewCoverShadowMath
import com.amplayer.navidrome.ui.player.SubViewMorphArtworkShape

private class TallCardFrameMemo {
    private var lastDpBits: Int = 0
    private var lastDirection: TallCardMorphDirection? = null
    private var lastStartRect: Rect? = null
    private var lastEndRect: Rect? = null
    private var lastFrame: TallCardMorphFrame? = null

    fun getOrEvaluate(
        dp: Float, direction: TallCardMorphDirection, startRect: Rect, endRect: Rect,
    ): TallCardMorphFrame {
        val bits = dp.toRawBits()
        val cached = lastFrame
        if (cached != null && bits == lastDpBits && direction == lastDirection &&
            startRect == lastStartRect && endRect == lastEndRect
        ) return cached
        return AnimatedArtworkTallCardMorphMath.evaluate(
            collapseProgress = dp, direction = direction, startRect = startRect, endRect = endRect,
            restingStartCornerDp = 0f,
            activeStartCornerDp = AnimatedArtworkTallCardMorphMath.DEFAULT_ACTIVE_START_CORNER_DP,
            endCornerDp = NowPlayingSubViewCoverShadowMath.COMPACT_CORNER_DP,
            endBorderAlpha = NowPlayingSubViewCoverShadowMath.COMPACT_BORDER_ALPHA,
            profile = TallCardMorphProfile.NowPlayingSubView,
        ).also {
            lastDpBits = bits; lastDirection = direction; lastStartRect = startRect; lastEndRect = endRect; lastFrame = it
        }
    }
}

/**
 * Root-coordinate Z3 unified tall-card morph overlay for portrait Now Playing animated covers
 * transitioning between full-bleed Controls (`Rect(0, 0, rootW, rootH)`, flush `0dp` -> `44dp`
 * display corners) and the `58dp` compact header square (`8dp` G2 corners, `0.14f` hairline).
 *
 * Mounted strictly behind `Column(.statusBarsPadding())` so drag handle, Controls title row,
 * compact header text, Lyrics/Queue list, scrubber, transport controls, volume bar, and bottom
 * dock stay unobstructed while the rounded tall card (artwork + full melt tail) shrinks/expands
 * over pure `FluidArtworkBackground` with zero draw-phase allocations.
 */
@Composable
internal fun NowPlayingAnimatedSubViewMorphOverlay(
    binding: NowPlayingAnimatedArtworkBinding,
    currentSong: Song?,
    isTargetControls: Boolean,
    isWideLayout: Boolean,
    detailProgress: Animatable<Float, AnimationVector1D>,
    expandProgress: () -> Float,
    rootCoordinatesProvider: () -> LayoutCoordinates?,
    compactHeaderArtRect: Rect?,
    modifier: Modifier = Modifier,
    isMorphSettled: Boolean = true,
) {
    val runtime = binding.runtime ?: return
    val pageState = binding.pageState
    val frameHolder = binding.frameHolder
    if (isWideLayout || !pageState.transition.hasAsset) return
    val canMorph = compactHeaderArtRect != null

    val shouldMount by remember(detailProgress, canMorph, isTargetControls, isMorphSettled, pageState.handoffProgressProvider) {
        derivedStateOf {
            isMorphSettled &&
                canMorph &&
                pageState.handoffProgressProvider() > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD &&
                NowPlayingSubViewCoverShadowMath.shouldMountMorphLayers(
                    detailProgress = detailProgress.value,
                    isTargetControls = isTargetControls,
                    isAnimating = detailProgress.isRunning,
                )
        }
    }
    if (!shouldMount) return

    val context = LocalContext.current
    val density = LocalDensity.current
    val colors = AmTheme.colors
    val heroArtworkVisibleProvider = LocalMiniPlayerHeroArtworkVisibleProvider.current
    val visibleForSheetProvider: () -> Boolean = remember(heroArtworkVisibleProvider, expandProgress) {
        {
            heroArtworkVisibleProvider?.invoke()
                ?: PlayerSheetMotionMath.isHeroArtworkVisible(
                    progress = expandProgress(),
                    hideForSubViewMorph = false,
                )
        }
    }

    val liveCoverHolder = LocalNowPlayingLiveCoverPainterHolder.current
    val heroRequest = remember(currentSong) { currentSong?.let { SubsonicCoverRequest.from(it, CoverArtTier.ORIGINAL) } }
    val preview = remember(context, heroRequest) { heroRequest?.cachedHeroPreview(context) }
    val resolvedPainter = rememberLiveNowPlayingCoverPainter(context, heroRequest, preview, liveCoverHolder)
    val thumbFallbackRequest = if (resolvedPainter == null) {
        remember(context, heroRequest) {
            heroRequest?.copy(tier = CoverArtTier.THUMBNAIL_240)?.toCoilImageRequest(context = context, crossfadeMillis = 0)
        }
    } else {
        null
    }
    val requestKey = pageState.transition.requestKey
    val morphDirection = if (isTargetControls) {
        TallCardMorphDirection.EXPAND_TO_FULL_BLEED
    } else {
        TallCardMorphDirection.COLLAPSE_TO_SQUARE
    }
    val morphFrameBitmap = resolveSubViewMorphFrameBitmap(
        direction = morphDirection,
        pausedCurrentFrame = frameHolder.pausedCurrentFrameFor(requestKey),
        firstFramePoster = pageState.firstFramePoster ?: frameHolder.firstFramePosterFor(requestKey),
    )
    val warmVideoAspectRatio = remember(runtime, requestKey, binding.album, binding.songs) {
        binding.album?.let {
            runtime.lookupCachedSync(it, binding.songs, includePoster = false)?.videoAspectRatio
        }
    }
    val effectiveVideoAspectRatio = pageState.videoAspectRatio ?: warmVideoAspectRatio
    val frameMemo = remember { TallCardFrameMemo() }
    val isExpandingToControls = morphDirection == TallCardMorphDirection.EXPAND_TO_FULL_BLEED

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val rootW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val rootH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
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
        val fullBleedHeightDp = maxHeight * stageFraction
        val fullScreenRect = Rect(0f, 0f, rootW, rootH)
        val rootOrigin = rootCoordinatesProvider()?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero
        val compactRectLocal = compactHeaderArtRect!!.translate(-rootOrigin.x, -rootOrigin.y)
        val staticSquareBaseDp = with(density) { minOf(rootW, rootH).toDp() }

        fun isOverlayActive(dp: Float, blend: Float): Boolean =
            visibleForSheetProvider() &&
                blend > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD &&
                NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(dp)

        fun evaluateFrame(dp: Float): TallCardMorphFrame = frameMemo.getOrEvaluate(
            dp = dp,
            direction = morphDirection,
            startRect = fullScreenRect,
            endRect = compactRectLocal,
        )

        val meltTailAlphaProvider: () -> Float = {
            val dp = detailProgress.value.coerceIn(0f, 1f)
            val blend = pageState.handoffProgressProvider()
            if (isOverlayActive(dp, blend)) evaluateFrame(dp).meltTailAlpha else 0f
        }

        // 1. Unified G2 rounded tall card containing top trimmed artwork stage + full melt tail.
        //    During EXPAND_TO_FULL_BLEED, sits ABOVE the 100% opaque 1:1 static square base so
        //    firstFramePoster fades in cleanly without cutouts and meltTailAlpha blooms smoothly.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(if (isExpandingToControls) 1f else 0f)
                .graphicsLayer {
                    val dp = detailProgress.value.coerceIn(0f, 1f)
                    val blend = pageState.handoffProgressProvider()
                    val frame = if (isOverlayActive(dp, blend)) evaluateFrame(dp) else null
                    val cardAlpha = if (frame != null) {
                        (frame.tallCardAlpha * AnimatedArtworkTransitionMath.smoothstep(blend)).coerceIn(0f, 1f)
                    } else 0f
                    if (frame == null || cardAlpha <= 0.002f) {
                        alpha = 0f; clip = false
                    } else {
                        alpha = cardAlpha
                        shape = SubViewMorphArtworkShape(frame.cardRect, frame.cornerRadiusDp)
                        clip = true
                    }
                },
            contentAlignment = Alignment.TopStart,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val dp = detailProgress.value.coerceIn(0f, 1f)
                        val blend = pageState.handoffProgressProvider()
                        val frame = if (isOverlayActive(dp, blend)) evaluateFrame(dp) else null
                        if (frame == null || frame.tallCardAlpha <= 0.002f) {
                            alpha = 0f
                        } else {
                            transformOrigin = TransformOrigin(0f, 0f)
                            translationX = frame.cardRect.left; translationY = frame.cardRect.top
                            scaleX = frame.tallCardContentScale; scaleY = frame.tallCardContentScale
                            alpha = 1f
                        }
                    },
            ) {
                if (meltSpec != null) {
                    NowPlayingBaseMeltCanvas(
                        meltSpec = meltSpec,
                        stageFraction = stageFraction,
                        alphaProvider = meltTailAlphaProvider,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                val stageModifier = Modifier.fillMaxWidth().height(fullBleedHeightDp).align(Alignment.TopCenter)
                if (morphFrameBitmap != null) {
                    AnimatedArtworkFeatheredFrozenFrame(
                        bitmap = morphFrameBitmap,
                        featherBottomFraction = AnimatedArtworkEdgeSampler.NOW_PLAYING_FEATHER_BOTTOM_FRACTION,
                        alphaProvider = { 1f },
                        edgeMargins = pageState.edgeMargins,
                        videoAspectRatio = effectiveVideoAspectRatio,
                        modifier = stageModifier,
                    )
                } else if (resolvedPainter != null) {
                    val invertedStops = remember { buildInvertedFeatherStops(AnimatedArtworkEdgeSampler.NOW_PLAYING_FEATHER_BOTTOM_FRACTION) }
                    Box(
                        modifier = stageModifier
                            .clipToBounds()
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .drawWithCache {
                                val eraseBrush = if (size.height > 1f) {
                                    Brush.verticalGradient(colorStops = invertedStops, startY = 0f, endY = size.height)
                                } else null
                                onDrawWithContent {
                                    drawContent()
                                    if (eraseBrush != null) drawRect(brush = eraseBrush, blendMode = BlendMode.DstOut)
                                }
                            },
                    ) {
                        Image(painter = resolvedPainter, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                }
                if (meltSpec != null) {
                    AnimatedArtworkMeltGradientCanvas(
                        centerStops = meltSpec.centerStops, leftStops = meltSpec.leftSideStops,
                        rightStops = meltSpec.rightSideStops, hasHorizontalHueSplit = meltSpec.hasHorizontalHueSplit,
                        topScrimStops = meltSpec.topScrimStops, alphaProvider = meltTailAlphaProvider, modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        // 2. Anchored 1:1 compact square at exact (cardRect.left, cardRect.top, cardRect.width):
        //    opaque base underneath on EXPAND_TO_FULL_BLEED; fading in cleanly on top on COLLAPSE.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(if (isExpandingToControls) 0f else 1f)
                .graphicsLayer {
                    val dp = detailProgress.value.coerceIn(0f, 1f)
                    val blend = pageState.handoffProgressProvider()
                    val frame = if (isOverlayActive(dp, blend)) evaluateFrame(dp) else null
                    if (frame == null || frame.squareArtworkAlpha <= 0.002f) {
                        alpha = 0f; clip = false
                    } else {
                        alpha = frame.squareArtworkAlpha
                        shape = SubViewMorphArtworkShape(frame.squareRect, frame.cornerRadiusDp)
                        clip = true
                    }
                },
            contentAlignment = Alignment.TopStart,
        ) {
            Box(
                modifier = Modifier
                    .size(staticSquareBaseDp)
                    .graphicsLayer {
                        val dp = detailProgress.value.coerceIn(0f, 1f)
                        val blend = pageState.handoffProgressProvider()
                        val frame = if (isOverlayActive(dp, blend)) evaluateFrame(dp) else null
                        if (frame == null || frame.squareArtworkAlpha <= 0.002f) {
                            alpha = 0f
                        } else {
                            val sq = frame.squareRect
                            val safeW = size.width.coerceAtLeast(1f); val safeH = size.height.coerceAtLeast(1f)
                            val s = maxOf(sq.width / safeW, sq.height / safeH).coerceIn(0.02f, 4f)
                            transformOrigin = TransformOrigin.Center
                            translationX = sq.center.x - safeW * 0.5f; translationY = sq.center.y - safeH * 0.5f
                            scaleX = s; scaleY = s; alpha = 1f
                        }
                    }
                    .background(colors.artworkPlaceholder),
                contentAlignment = Alignment.Center,
            ) {
                if (resolvedPainter != null) {
                    Image(painter = resolvedPainter, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    Image(
                        painter = rememberVectorPainter(AmIcons.MusicNote), contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.labelTertiary),
                        modifier = Modifier.size(staticSquareBaseDp * 0.44f),
                    )
                    if (thumbFallbackRequest != null) {
                        AsyncImage(
                            model = thumbFallbackRequest, contentDescription = null, contentScale = ContentScale.Crop,
                            onSuccess = { state ->
                                liveCoverHolder?.publish(heroRequest?.artworkIdentityKey, state.painter, NowPlayingLiveCoverPainterHolder.PRIORITY_THUMBNAIL)
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }

            // Analytic rounded hairline border matching SubViewMorphArtworkShape during 120Hz flight;
            // outer alpha = squareArtworkAlpha naturally produces frame.borderAlpha (0.14f * squareAlpha).
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val borderStroke = Stroke(width = NowPlayingSubViewCoverShadowMath.COMPACT_BORDER_WIDTH_DP.dp.toPx())
                        val borderColor = Color.White.copy(alpha = NowPlayingSubViewCoverShadowMath.COMPACT_BORDER_ALPHA)
                        onDrawBehind {
                            val dp = detailProgress.value.coerceIn(0f, 1f)
                            val blend = pageState.handoffProgressProvider()
                            if (!isOverlayActive(dp, blend)) return@onDrawBehind
                            val frame = evaluateFrame(dp)
                            if (frame.borderAlpha <= 0.002f) return@onDrawBehind
                            val sq = frame.squareRect
                            val w = sq.width.coerceAtLeast(1f); val h = sq.height.coerceAtLeast(1f)
                            val rPx = frame.cornerRadiusDp.dp.toPx().coerceIn(0f, minOf(w, h) * 0.5f)
                            drawRoundRect(
                                color = borderColor,
                                topLeft = Offset(sq.left, sq.top),
                                size = Size(w, h),
                                cornerRadius = CornerRadius(rPx, rPx),
                                style = borderStroke,
                            )
                        }
                    },
            )
        }
    }
}

/**
 * Zero-allocation Controls title/chrome alpha synced identically to
 * [AnimatedArtworkTallCardMorphMath.evaluate]'s `fullBleedChromeAlpha`:
 * - Opening (`Controls -> Lyrics/Queue`): fades out over `dp in [0.00f, 0.28f]`.
 * - Closing (`Lyrics/Queue -> Controls`): fades in cleanly near landing over `dp in [0.35f, 0.05f]`.
 */
internal fun computeControlsDynamicChromeAlpha(
    detailProgress: Float,
    isClosingToControls: Boolean,
): Float {
    val p = if (detailProgress.isFinite()) detailProgress.coerceIn(0f, 1f) else 0f
    return if (isClosingToControls) {
        val high = AnimatedArtworkTallCardMorphMath.EXPAND_CHROME_IN_START
        val low = AnimatedArtworkTallCardMorphMath.EXPAND_CHROME_IN_END
        AnimatedArtworkTransitionMath.smoothstep(((high - p) / (high - low)).coerceIn(0f, 1f))
    } else {
        val end = AnimatedArtworkTallCardMorphMath.COLLAPSE_CHROME_OUT_END
        1f - AnimatedArtworkTransitionMath.smoothstep((p / end).coerceIn(0f, 1f))
    }
}

/**
 * Builds inverted `DstOut` bottom feather stops mathematically equivalent to `DstIn` at
 * `alpha = 1f` (`1f - dstOutAlpha == FEATHER_STOP_ALPHAS`), allowing zero-allocation per-frame
 * feather fade by varying only `drawRect(alpha = featherStrength)`.
 */
internal fun buildInvertedFeatherStops(featherBottomFraction: Float): Array<Pair<Float, Color>> {
    val clampedFeather = featherBottomFraction.coerceIn(0f, 0.45f)
    val startFrac = (1f - clampedFeather).coerceIn(0f, 1f)
    val fractions = AnimatedArtworkEdgeSampler.FEATHER_STOP_FRACTIONS
    val alphas = AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS
    return Array(fractions.size + 1) { idx ->
        if (idx == 0) {
            0f to Color.Transparent
        } else {
            val sIdx = idx - 1
            val frac = (startFrac + fractions[sIdx] * clampedFeather).coerceIn(0f, 1f)
            val eraseAlpha = (1f - alphas[sIdx]).coerceIn(0f, 1f)
            frac to Color.White.copy(alpha = eraseAlpha)
        }
    }
}

internal fun lerpRect(start: Rect, end: Rect, fraction: Float): Rect {
    val t = fraction.coerceIn(0f, 1f)
    return Rect(
        left = lerp(start.left, end.left, t),
        top = lerp(start.top, end.top, t),
        right = lerp(start.right, end.right, t),
        bottom = lerp(start.bottom, end.bottom, t),
    )
}
