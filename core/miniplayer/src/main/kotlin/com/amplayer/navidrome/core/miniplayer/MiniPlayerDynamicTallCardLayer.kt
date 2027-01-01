package com.amplayer.navidrome.core.miniplayer

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkFeatheredFrozenFrame
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkMeltGradientCanvas
import com.amplayer.navidrome.core.designsystem.components.NowPlayingBaseMeltCanvas
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassOuterContactStrokeColor
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassSurfaceLightWeight
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.physics.drawDualContrastGlassContourInRect
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning

/**
 * Hardware analytic rounded-rectangle clip defined in overlay pixel coordinates so the unified
 * morph container and flying artwork clip cleanly via HWUI's zero-allocation `Outline.Rounded`
 * fast path without per-frame `Path` allocations or full-screen stencil masks.
 */
@Immutable
internal data class DynamicMorphContainerShape(
    private val rect: Rect,
    private val cornerRadiusPx: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val w = rect.width.coerceAtLeast(1f)
        val h = rect.height.coerceAtLeast(1f)
        val maxR = minOf(w, h) * 0.5f
        val r = cornerRadiusPx.coerceIn(0f, maxR)
        return if (r <= 0.5f) {
            Outline.Rectangle(
                Rect(
                    left = rect.left,
                    top = rect.top,
                    right = rect.left + w,
                    bottom = rect.top + h,
                ),
            )
        } else {
            Outline.Rounded(
                RoundRect(
                    left = rect.left,
                    top = rect.top,
                    right = rect.left + w,
                    bottom = rect.top + h,
                    cornerRadius = CornerRadius(r, r),
                ),
            )
        }
    }
}

/**
 * Layer 3 Sub-layer A (Dynamic Only): full-bleed adaptive melt backdrop rendered inside the
 * unified `containerRect` clip behind [MiniPlayerDynamicFlyingArtworkLayer]. Melts smoothly into
 * the pre-mounted Liquid Glass vessel across `p in [0.74, 0.14]` matching static Now Playing.
 */
@Composable
internal fun MiniPlayerDynamicMeltBackdropLayer(
    snapshot: MiniPlayerDynamicArtworkSnapshot,
    stageFraction: Float,
    dynamicFrameProvider: () -> MiniPlayerDynamicMorphFrame,
    fallbackBackdropColor: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                val dyn = dynamicFrameProvider()
                val combined = (dyn.meltBackdropAlpha * dyn.dynamicLayerHandoffAlpha).coerceIn(0f, 1f)
                alpha = if (combined <= 0.002f) 0f else combined
            },
    ) {
        val meltSpec = snapshot.meltSpec
        if (meltSpec != null) {
            NowPlayingBaseMeltCanvas(
                meltSpec = meltSpec,
                stageFraction = stageFraction,
                alphaProvider = { 1f },
                modifier = Modifier.fillMaxSize(),
            )
            AnimatedArtworkMeltGradientCanvas(
                centerStops = meltSpec.centerStops,
                leftStops = meltSpec.leftSideStops,
                rightStops = meltSpec.rightSideStops,
                hasHorizontalHueSplit = meltSpec.hasHorizontalHueSplit,
                topScrimStops = meltSpec.topScrimStops,
                alphaProvider = { 1f },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .background(fallbackBackdropColor),
            )
        }
    }
}

/**
 * Layer 3 Sub-layer B (Dynamic Only): flying dynamic artwork card gliding inside the unified
 * `containerRect` from top-aligned full-width stage (`p = 1f`) to the `1:1` MiniPlayer thumbnail
 * slot (`p = 0f`) using zero-allocation dual-layer feather-to-solid blending and end-of-flight
 * static thumbnail crossfade.
 */
@Composable
internal fun MiniPlayerDynamicFlyingArtworkLayer(
    snapshot: MiniPlayerDynamicArtworkSnapshot,
    stageFraction: Float,
    frameProvider: () -> MiniPlayerMorphFrame,
    dynamicFrameProvider: () -> MiniPlayerDynamicMorphFrame,
    progressProvider: () -> Float,
    flyingPainter: Painter?,
    coverTitle: String?,
    borderColorProvider: () -> Color,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val stageWidthDp = maxWidth
        val stageHeightDp = maxHeight * stageFraction
        val launchSquareSizeDp = minOf(maxWidth, maxHeight)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val dyn = dynamicFrameProvider()
                    val handoffAlpha = dyn.dynamicLayerHandoffAlpha
                    if (handoffAlpha <= 0.002f) {
                        alpha = 0f
                        clip = false
                    } else {
                        val frame = frameProvider()
                        val rect = frame.artworkRect
                        val minDim = minOf(rect.width, rect.height).coerceAtLeast(1f)
                        val maxSquirclePx = maxOf(
                            MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP.dp.toPx(),
                            minDim * MiniPlayerDynamicMorphMath.MAX_DYNAMIC_ARTWORK_CORNER_RATIO,
                        )
                        val cornerPx = frame.artworkCornerDp.dp.toPx()
                            .coerceIn(0f, minOf(maxSquirclePx, minDim * 0.5f))
                        alpha = handoffAlpha
                        shape = DynamicMorphContainerShape(rect = rect, cornerRadiusPx = cornerPx)
                        clip = true
                    }
                },
            contentAlignment = Alignment.TopStart,
        ) {
            Box(
                modifier = Modifier
                    .size(width = stageWidthDp, height = stageHeightDp)
                    .graphicsLayer {
                        val dyn = dynamicFrameProvider()
                        if (dyn.dynamicLayerHandoffAlpha <= 0.002f) {
                            alpha = 0f
                            return@graphicsLayer
                        }
                        val frame = frameProvider()
                        val t = MiniPlayerDynamicMorphMath.computeDynamicStageTransform(
                            artworkRect = frame.artworkRect,
                            stageWidthPx = size.width,
                            stageHeightPx = size.height,
                            progress = progressProvider(),
                        )
                        transformOrigin = TransformOrigin(0.5f, 0f)
                        translationX = t.translationX
                        translationY = t.translationY
                        scaleX = t.scale
                        scaleY = t.scale
                        alpha = 1f
                    },
            ) {
                val posterBitmap = snapshot.posterBitmap
                if (posterBitmap != null) {
                    // Fixed feathered layer (0 Shader rebuilds / 0 Offscreen FBO), skipped once solid.
                    AnimatedArtworkFeatheredFrozenFrame(
                        bitmap = posterBitmap,
                        featherBottomFraction = AnimatedArtworkEdgeSampler.NOW_PLAYING_FEATHER_BOTTOM_FRACTION,
                        alphaProvider = {
                            if (dynamicFrameProvider().solidCoverAlpha >= 0.999f) 0f else 1f
                        },
                        edgeMargins = snapshot.edgeMargins,
                        contentDescription = coverTitle,
                        videoAspectRatio = snapshot.videoAspectRatio,
                        modifier = Modifier.fillMaxSize(),
                    )
                    // Unfeathered solid layer (0f feather), skipped when <= 0.001f; SrcOver fills
                    // the bottom feather band smoothly into a crisp rounded card without color shift.
                    AnimatedArtworkFeatheredFrozenFrame(
                        bitmap = posterBitmap,
                        featherBottomFraction = 0f,
                        alphaProvider = { dynamicFrameProvider().solidCoverAlpha },
                        edgeMargins = snapshot.edgeMargins,
                        contentDescription = null,
                        videoAspectRatio = snapshot.videoAspectRatio,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (flyingPainter != null) {
                    Image(
                        painter = flyingPainter,
                        contentDescription = coverTitle,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            if (flyingPainter != null) {
                Box(
                    modifier = Modifier
                        .size(launchSquareSizeDp)
                        .graphicsLayer {
                            val dyn = dynamicFrameProvider()
                            val thumbAlpha = dyn.launchThumbCrossfadeAlpha
                            if (dyn.dynamicLayerHandoffAlpha <= 0.002f || thumbAlpha <= 0.002f) {
                                alpha = 0f
                            } else {
                                val frame = frameProvider()
                                val transform = MiniPlayerMorphEngine.computeMorphArtworkTransform(
                                    artworkRect = frame.artworkRect,
                                    baseWidthPx = size.width,
                                    baseHeightPx = size.height,
                                )
                                transformOrigin = TransformOrigin(0.5f, 0.5f)
                                translationX = transform.translationX
                                translationY = transform.translationY
                                scaleX = transform.scale
                                scaleY = transform.scale
                                alpha = thumbAlpha
                            }
                        },
                ) {
                    Image(
                        painter = flyingPainter,
                        contentDescription = coverTitle,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val borderStroke = Stroke(width = 1.dp.toPx())
                        onDrawBehind {
                            val dyn = dynamicFrameProvider()
                            val thumbAlpha = dyn.launchThumbCrossfadeAlpha
                            if (dyn.dynamicLayerHandoffAlpha <= 0.002f || thumbAlpha <= 0.002f) {
                                return@onDrawBehind
                            }
                            val frame = frameProvider()
                            val rect = frame.artworkRect
                            val w = rect.width.coerceAtLeast(1f)
                            val h = rect.height.coerceAtLeast(1f)
                            val minDim = minOf(w, h)
                            val maxSquirclePx = maxOf(
                                MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP.dp.toPx(),
                                minDim * MiniPlayerDynamicMorphMath.MAX_DYNAMIC_ARTWORK_CORNER_RATIO,
                            )
                            val crPx = frame.artworkCornerDp.dp.toPx()
                                .coerceIn(0f, minOf(maxSquirclePx, minDim * 0.5f))
                            val baseColor = borderColorProvider()
                            drawRoundRect(
                                color = baseColor.copy(alpha = (baseColor.alpha * thumbAlpha).coerceIn(0f, 1f)),
                                topLeft = rect.topLeft,
                                size = Size(w, h),
                                cornerRadius = CornerRadius(crPx, crPx),
                                style = borderStroke,
                            )
                        }
                    },
            )
        }
    }
}

/**
 * Shared resting MiniPlayer title/artist/controls row rendered at crisp 1:1 scale inside Layer 3
 * for both static and dynamic artwork modes, shifting smoothly via `coverClearanceShift` (LTR/RTL)
 * so revealing title text never collides with the flying artwork.
 */
@Composable
internal fun MorphMiniChromeLayer(
    miniData: MiniPlayerUiData,
    compactMode: Boolean,
    miniWidthDp: Dp,
    miniHeightDp: Dp,
    miniChromeStartDp: Dp,
    artworkGapDp: Dp,
    isOccludedByModal: Boolean,
    frameProvider: () -> MiniPlayerMorphFrame,
    backdropDarknessProvider: () -> Float?,
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(
        modifier = Modifier
            .width(miniWidthDp)
            .height(miniHeightDp)
            .graphicsLayer {
                val frame = frameProvider()
                val vesselRect = frame.containerRect
                val maxRowTop = (vesselRect.bottom - size.height).coerceAtLeast(vesselRect.top)
                alpha = frame.miniChromeAlpha
                translationX = MiniPlayerDynamicMorphMath.computeMorphMiniChromeTranslationX(
                    containerRect = vesselRect,
                    artworkRect = frame.artworkRect,
                    rowWidthPx = size.width,
                    miniChromeStartPx = miniChromeStartDp.toPx(),
                    artworkGapPx = artworkGapDp.toPx(),
                    isRtl = isRtl,
                )
                translationY = (frame.artworkRect.center.y - size.height * 0.5f)
                    .coerceIn(vesselRect.top, maxRowTop)
            }
            .padding(start = miniChromeStartDp, end = MiniPlayerChromeSpec.HORIZONTAL_END_PADDING_DP.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MiniPlayerChromeContent(
            state = miniData,
            compactMode = compactMode,
            interactive = false,
            backdropDarknessProvider = backdropDarknessProvider,
            marqueeEnabled = false,
            renderMarqueeEdgeFade = !isOccludedByModal,
            animateBufferingSpinner = !isOccludedByModal,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * Unclipped Layer 4 front dual-contrast glass contour (0.75dp dark contour + Fresnel specular ring
 * + 0.5dp contact hairline) matching [MiniPlayerBar]'s `onDrawFront` 1:1 across static and dynamic
 * artwork modes.
 */
@Composable
internal fun MorphVesselFrontContourLayer(
    sheetState: MiniPlayerSheetState,
    backdrop: LiquidBackdrop?,
    isDarkSurface: Boolean,
    highlightTuning: LiquidPressHighlightTuning,
    frameProvider: () -> MiniPlayerMorphFrame,
    opticalStateProvider: (MiniPlayerMorphFrame) -> MiniPlayerVesselOpticalState,
    backdropDarknessProvider: () -> Float?,
    restingGlassTokensProvider: () -> MiniPlayerRestingGlassTokens,
) {
    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val f = frameProvider()
                val rect = f.containerRect
                val jelly = f.containerJelly
                val applyJellyTranslationY = sheetState.geometryDirection != MiniPlayerMorphDirection.COLLAPSING
                transformOrigin = TransformOrigin(
                    pivotFractionX = (rect.center.x / size.width.coerceAtLeast(1f)).coerceIn(0f, 1f),
                    pivotFractionY = (rect.center.y / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f),
                )
                translationX = jelly.translationXDp.dp.toPx()
                translationY = if (applyJellyTranslationY) jelly.translationYDp.dp.toPx() else 0f
                scaleX = jelly.scaleX
                scaleY = jelly.scaleY
            }
            .drawBehind {
                val f = frameProvider()
                val optical = opticalStateProvider(f)
                val contourWeight = (optical.highlightWeight * f.morphSurfaceAlpha).coerceIn(0f, 1f)
                if (optical.vesselLayerAlpha <= 0.001f || contourWeight <= 0.002f) return@drawBehind
                val rect = f.containerRect
                if (rect.width <= 2f || rect.height <= 2f) return@drawBehind
                val maxR = (minOf(rect.width, rect.height) * 0.5f).coerceAtLeast(0f)
                val cr = f.containerCornerRadiusPx.coerceIn(0f, maxR)
                val darkness = backdropDarknessProvider()
                val contactStroke = resolveLiquidGlassOuterContactStrokeColor(
                    isDarkSurface = isDarkSurface,
                    backdropDarkness = darkness,
                )
                val contactAlpha = (contactStroke.alpha * contourWeight).coerceIn(0f, 1f)
                if (backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val liveDarkness = darkness?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                        ?: if (isDarkSurface) 1f else 0f
                    val liveLightWeight = resolveLiquidGlassSurfaceLightWeight(
                        isDarkSurface = isDarkSurface,
                        faceDarkFraction = liveDarkness,
                    )
                    drawDualContrastGlassContourInRect(
                        rect = rect,
                        cornerRadiusPx = cr,
                        isLightSurface = liveLightWeight >= 0.5f,
                        edgeBoost = 0f,
                        tuning = highlightTuning,
                        includeSpecularHighlight = true,
                        alphaMultiplier = contourWeight,
                        lightSurfaceWeight = liveLightWeight,
                        backdropDarkness = liveDarkness,
                    )
                } else {
                    val restingTokens = restingGlassTokensProvider()
                    val borderBrush = Brush.verticalGradient(
                        colors = listOf(
                            restingTokens.fallbackBorderTop.copy(
                                alpha = restingTokens.fallbackBorderTop.alpha * contourWeight,
                            ),
                            restingTokens.fallbackBorderBottom.copy(
                                alpha = restingTokens.fallbackBorderBottom.alpha * contourWeight,
                            ),
                        ),
                        startY = rect.top,
                        endY = rect.bottom,
                    )
                    drawRoundRect(
                        brush = borderBrush,
                        topLeft = rect.topLeft,
                        size = rect.size,
                        cornerRadius = CornerRadius(cr, cr),
                        style = Stroke(width = 0.5.dp.toPx()),
                    )
                }
                if (contactAlpha > 0.002f) {
                    drawRoundRect(
                        color = contactStroke.copy(alpha = contactAlpha),
                        topLeft = rect.topLeft,
                        size = rect.size,
                        cornerRadius = CornerRadius(cr, cr),
                        style = Stroke(width = 0.5.dp.toPx()),
                    )
                }
            },
    )
}
