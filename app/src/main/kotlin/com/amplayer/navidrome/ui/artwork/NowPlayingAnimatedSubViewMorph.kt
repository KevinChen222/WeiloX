package com.amplayer.navidrome.ui.artwork

import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import coil3.compose.AsyncImage
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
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
import kotlin.math.roundToInt
import ui.feice.mochi.shape.MochiRoundedRectangle

/**
 * Root-coordinate single-driver morph overlay for portrait Now Playing animated covers moving
 * between full-bleed Controls (`y = 0`, `0dp` corners, bottom edge feather) and the `58dp`
 * compact header tile (`8dp` G2 corners, `0.14f` hairline border).
 *
 * Mounted directly inside `NowPlayingFullScreen`'s root `Box` so top-flush `y = 0` geometry is
 * never negative-Y clipped by `NowPlayingPortraitStage`, and reads `detailProgress` plus
 * `handoffProgressProvider` strictly in draw/layer phases for zero 120Hz recompositions.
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
) {
    val pageState = binding.pageState
    val frameHolder = binding.frameHolder
    if (isWideLayout || binding.runtime == null || !pageState.transition.hasAsset) return
    val heroRect = frameHolder.heroArtworkRect
    val canMorph = heroRect != null && compactHeaderArtRect != null

    val shouldMount by remember(detailProgress, canMorph, isTargetControls, pageState.handoffProgressProvider) {
        derivedStateOf {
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
    val frozenFrame = frameHolder.frameFor(pageState.transition.requestKey)

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val rootW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val rootH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val viewportAspect = if (maxHeight.value > 1f) maxWidth.value / maxHeight.value else 0.45f
        val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(
            videoAspectRatio = pageState.videoAspectRatio,
            viewportAspectRatio = viewportAspect,
            isNowPlaying = true,
        )
        val fullBleedWidthDp = maxWidth
        val fullBleedHeightDp = maxHeight * stageFraction
        val fullBleedHeightPx = (rootH * stageFraction).coerceAtLeast(1f)
        val fullBleedRect = Rect(0f, 0f, rootW, fullBleedHeightPx)
        val rootOrigin = rootCoordinatesProvider()?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero
        val heroRectLocal = heroRect!!.translate(-rootOrigin.x, -rootOrigin.y)
        val compactRectLocal = compactHeaderArtRect!!.translate(-rootOrigin.x, -rootOrigin.y)
        // 1:1 base size for the static cover guarantees exact uncropped parity with the 58dp square
        // compact header thumbnail on landing, while the full-bleed base size for the captured video
        // frame guarantees exact center-crop parity with TextureView at Controls departure/return.
        val staticSquareBaseDp = with(density) { minOf(rootW, fullBleedHeightPx).toDp() }
        val featherStops = remember {
            buildInvertedFeatherStops(AnimatedArtworkEdgeSampler.FEATHER_BOTTOM_FRACTION)
        }

        fun computeMorphRect(dp: Float, blend: Float): Rect {
            val blendT = AnimatedArtworkTransitionMath.smoothstep(blend)
            val startRect = lerpRect(heroRectLocal, fullBleedRect, blendT)
            return lerpRect(startRect, compactRectLocal, dp)
        }

        fun isOverlayActive(dp: Float, blend: Float): Boolean =
            visibleForSheetProvider() &&
                blend > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD &&
                NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(dp)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val dp = detailProgress.value.coerceIn(0f, 1f)
                    val blend = pageState.handoffProgressProvider()
                    if (!isOverlayActive(dp, blend)) {
                        alpha = 0f
                        clip = false
                    } else {
                        val curRect = computeMorphRect(dp, blend)
                        val cornerDp = AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicCornerDp(dp, blend)
                        compositingStrategy = CompositingStrategy.Offscreen
                        alpha = 1f
                        shape = SubViewMorphArtworkShape(rect = curRect, cornerRadiusDp = cornerDp)
                        clip = true
                    }
                }
                .drawWithCache {
                    val dstOutFeatherBrush = if (size.height > 1f) {
                        Brush.verticalGradient(colorStops = featherStops, startY = 0f, endY = size.height)
                    } else {
                        null
                    }
                    onDrawWithContent {
                        drawContent()
                        val dp = detailProgress.value.coerceIn(0f, 1f)
                        val blend = pageState.handoffProgressProvider()
                        if (!isOverlayActive(dp, blend)) return@onDrawWithContent
                        val curRect = computeMorphRect(dp, blend)
                        val featherStrength = AnimatedArtworkTransitionMath.computeNowPlayingSubViewFeatherStrength(dp, blend)
                        if (featherStrength > 0.002f && dstOutFeatherBrush != null &&
                            curRect.width > 1f && curRect.height > 1f && size.width > 1f && size.height > 1f
                        ) {
                            withTransform({
                                translate(left = curRect.left, top = curRect.top)
                                scale(
                                    scaleX = curRect.width / size.width,
                                    scaleY = curRect.height / size.height,
                                    pivot = Offset.Zero,
                                )
                            }) {
                                drawRect(
                                    brush = dstOutFeatherBrush,
                                    alpha = featherStrength,
                                    blendMode = BlendMode.DstOut,
                                )
                            }
                        }
                        val borderAlpha = AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicBorderAlpha(dp, blend)
                        if (borderAlpha > 0.002f) {
                            val cornerDp = AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicCornerDp(dp, blend)
                            val w = curRect.width.coerceAtLeast(1f)
                            val h = curRect.height.coerceAtLeast(1f)
                            val qW = ((w * 2f).roundToInt().coerceAtLeast(1)) * 0.5f
                            val qH = ((h * 2f).roundToInt().coerceAtLeast(1)) * 0.5f
                            val outline = MochiRoundedRectangle(cornerDp.dp).createOutline(
                                size = Size(w, h),
                                layoutDirection = layoutDirection,
                                density = this,
                            )
                            translate(left = curRect.left, top = curRect.top) {
                                scale(scaleX = w / qW, scaleY = h / qH, pivot = Offset.Zero) {
                                    drawOutline(
                                        outline = outline,
                                        color = Color.White.copy(alpha = borderAlpha),
                                        style = Stroke(width = NowPlayingSubViewCoverShadowMath.COMPACT_BORDER_WIDTH_DP.dp.toPx()),
                                    )
                                }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.TopStart,
        ) {
            // Static cover layer underneath (visible as the captured video frame crossfades out).
            Box(
                modifier = Modifier
                    .size(staticSquareBaseDp)
                    .graphicsLayer {
                        val dp = detailProgress.value.coerceIn(0f, 1f)
                        val blend = pageState.handoffProgressProvider()
                        if (!isOverlayActive(dp, blend)) {
                            alpha = 0f
                        } else {
                            val curRect = computeMorphRect(dp, blend)
                            val safeW = size.width.coerceAtLeast(1f)
                            val safeH = size.height.coerceAtLeast(1f)
                            val uniformScale = maxOf(curRect.width / safeW, curRect.height / safeH).coerceIn(0.02f, 4f)
                            transformOrigin = TransformOrigin.Center
                            translationX = curRect.center.x - safeW * 0.5f
                            translationY = curRect.center.y - safeH * 0.5f
                            scaleX = uniformScale
                            scaleY = uniformScale
                            alpha = 1f
                        }
                    }
                    .background(colors.artworkPlaceholder),
                contentAlignment = Alignment.Center,
            ) {
                if (resolvedPainter != null) {
                    Image(
                        painter = resolvedPainter,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Image(
                        painter = rememberVectorPainter(AmIcons.MusicNote),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.labelTertiary),
                        modifier = Modifier.size(staticSquareBaseDp * 0.44f),
                    )
                    if (thumbFallbackRequest != null) {
                        AsyncImage(
                            model = thumbFallbackRequest,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            onSuccess = { state ->
                                liveCoverHolder?.publish(
                                    heroRequest?.artworkIdentityKey,
                                    state.painter,
                                    NowPlayingLiveCoverPainterHolder.PRIORITY_THUMBNAIL,
                                )
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }

            // Captured dynamic video frame layered on top, crossfading smoothly to static mid-flight.
            if (frozenFrame != null) {
                Box(
                    modifier = Modifier
                        .size(width = fullBleedWidthDp, height = fullBleedHeightDp)
                        .graphicsLayer {
                            val dp = detailProgress.value.coerceIn(0f, 1f)
                            val blend = pageState.handoffProgressProvider()
                            val frameAlpha = AnimatedArtworkTransitionMath.computeNowPlayingSubViewFrameAlpha(dp, blend)
                            if (!isOverlayActive(dp, blend) || frameAlpha <= 0.002f) {
                                alpha = 0f
                            } else {
                                val curRect = computeMorphRect(dp, blend)
                                val safeW = size.width.coerceAtLeast(1f)
                                val safeH = size.height.coerceAtLeast(1f)
                                val uniformScale = maxOf(curRect.width / safeW, curRect.height / safeH).coerceIn(0.02f, 4f)
                                transformOrigin = TransformOrigin.Center
                                translationX = curRect.center.x - safeW * 0.5f
                                translationY = curRect.center.y - safeH * 0.5f
                                scaleX = uniformScale
                                scaleY = uniformScale
                                alpha = frameAlpha
                            }
                        },
                ) {
                    Image(
                        bitmap = frozenFrame,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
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
    return Array(FeatheredAnimatedArtworkView.FEATHER_STOP_FRACTIONS.size + 1) { idx ->
        if (idx == 0) {
            0f to Color.Transparent
        } else {
            val sIdx = idx - 1
            val frac = (startFrac + FeatheredAnimatedArtworkView.FEATHER_STOP_FRACTIONS[sIdx] * clampedFeather)
                .coerceIn(0f, 1f)
            val eraseAlpha = (1f - FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS[sIdx]).coerceIn(0f, 1f)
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

/**
 * Captures the topmost visible [TextureView] overlapping [targetWindowBounds] in reverse Z-order
 * so expanded Now Playing always captures its own foreground video surface even when an occluded
 * Album Detail screen underneath also hosts a [TextureView].
 */
internal fun captureTopmostVisibleTextureFrame(
    rootView: View,
    targetWindowBounds: Rect?,
    videoAspectRatio: Float?,
): ImageBitmap? {
    val texture = findTopmostMatchingTextureView(rootView, targetWindowBounds)
        ?: findMatchingTextureView(rootView, targetWindowBounds)
        ?: return null
    if (!texture.isAvailable || texture.width <= 0 || texture.height <= 0) return null
    val (targetW, targetH) = computeFrozenFrameCaptureSize(
        viewWidth = texture.width,
        viewHeight = texture.height,
        videoAspectRatio = videoAspectRatio,
    )
    return try {
        texture.getBitmap(targetW, targetH)?.asImageBitmap()
    } catch (_: Throwable) {
        null
    }
}

private fun findTopmostMatchingTextureView(view: View, targetWindowBounds: Rect?): TextureView? {
    if (view is ViewGroup) {
        for (i in view.childCount - 1 downTo 0) {
            val found = findTopmostMatchingTextureView(view.getChildAt(i), targetWindowBounds)
            if (found != null) return found
        }
    }
    if (view is TextureView && view.isAvailable && view.isShown && view.width > 0 && view.height > 0) {
        if (targetWindowBounds == null || targetWindowBounds.isEmpty) return view
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        val viewRect = Rect(
            left = loc[0].toFloat(),
            top = loc[1].toFloat(),
            right = (loc[0] + view.width).toFloat(),
            bottom = (loc[1] + view.height).toFloat(),
        )
        if (viewRect.overlaps(targetWindowBounds)) return view
    }
    return null
}
