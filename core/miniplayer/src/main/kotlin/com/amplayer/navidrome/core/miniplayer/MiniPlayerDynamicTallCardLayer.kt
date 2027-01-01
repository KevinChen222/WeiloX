package com.amplayer.navidrome.core.miniplayer

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
 * Hardware analytic rounded-rectangle clip defined in overlay pixel coordinates so the
 * identity-transform content host and Layer 2.5 tall card clip cleanly via HWUI's zero-allocation
 * `Outline.Rounded` fast path without per-frame `Path` allocations or full-screen stencil masks.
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
 * Layer 2.5 double-layer nested dynamic tall-card overlay for [UnifiedMiniPlayerHost].
 *
 * Mounted ONLY while `isDynamicTallCardMode && (!sheetState.expandedHandoffLatched || sheetState.isDragging)`
 * so settled expanded playback incurs zero idle Compose or GPU cost. All per-frame progress reads
 * occur exclusively inside `graphicsLayer` / `drawWithCache` lambdas (zero 120Hz recomposition).
 */
@Composable
internal fun MiniPlayerDynamicTallCardLayer(
    snapshot: MiniPlayerDynamicArtworkSnapshot,
    dynamicFrameProvider: () -> MiniPlayerDynamicMorphFrame,
    isActiveOwnerProvider: () -> Boolean,
    flyingPainter: Painter?,
    coverTitle: String?,
    fallbackBackdropColor: Color,
    borderColorProvider: () -> Color,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val viewportAspect = if (maxHeight.value > 1f) maxWidth.value / maxHeight.value else 0.45f
        val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(
            videoAspectRatio = snapshot.videoAspectRatio,
            viewportAspectRatio = viewportAspect,
            isNowPlaying = true,
        )
        val videoStageHeight = maxHeight * stageFraction
        val launchSquareSizeDp = minOf(maxWidth, maxHeight)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    if (!isActiveOwnerProvider()) {
                        alpha = 0f
                        clip = false
                        return@graphicsLayer
                    }
                    val frame = dynamicFrameProvider()
                    if (frame.tallCardLayerAlpha <= 0.002f) {
                        alpha = 0f
                        clip = false
                    } else {
                        alpha = frame.tallCardLayerAlpha
                        if (frame.clipCard) {
                            shape = DynamicMorphContainerShape(
                                rect = frame.innerCardRect,
                                cornerRadiusPx = frame.cardCornerPx,
                            )
                            clip = true
                        } else {
                            clip = false
                        }
                    }
                },
            contentAlignment = Alignment.TopStart,
        ) {
            // Full-bleed dynamic tall-card composition uniformly scaled from top-center so the
            // artwork stage expands organically from the 30dp thumbnail with zero curtain clipping.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val frame = dynamicFrameProvider()
                        transformOrigin = TransformOrigin(0.5f, 0f)
                        translationX = frame.contentTranslationX
                        translationY = frame.contentTranslationY
                        scaleX = frame.contentScale
                        scaleY = frame.contentScale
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
                } else {
                    Spacer(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(fallbackBackdropColor),
                    )
                }

                val stageModifier = Modifier
                    .fillMaxWidth()
                    .height(videoStageHeight)
                    .align(Alignment.TopCenter)
                val posterBitmap = snapshot.posterBitmap
                if (posterBitmap != null) {
                    AnimatedArtworkFeatheredFrozenFrame(
                        bitmap = posterBitmap,
                        featherBottomFraction = AnimatedArtworkEdgeSampler.NOW_PLAYING_FEATHER_BOTTOM_FRACTION,
                        alphaProvider = { 1f },
                        edgeMargins = snapshot.edgeMargins,
                        contentDescription = coverTitle,
                        videoAspectRatio = snapshot.videoAspectRatio,
                        modifier = stageModifier,
                    )
                } else if (flyingPainter != null) {
                    Image(
                        painter = flyingPainter,
                        contentDescription = coverTitle,
                        contentScale = ContentScale.Crop,
                        modifier = stageModifier,
                    )
                }

                if (meltSpec != null) {
                    AnimatedArtworkMeltGradientCanvas(
                        centerStops = meltSpec.centerStops,
                        leftStops = meltSpec.leftSideStops,
                        rightStops = meltSpec.rightSideStops,
                        hasHorizontalHueSplit = meltSpec.hasHorizontalHueSplit,
                        topScrimStops = meltSpec.topScrimStops,
                        alphaProvider = { dynamicFrameProvider().meltTailAlpha },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            // Brief 1:1 launch/landing thumbnail crossfade aligned to innerCardRect top-center
            // for a 0px resting MiniPlayerBar seam without exposing underlying capsule text.
            if (flyingPainter != null) {
                Box(
                    modifier = Modifier
                        .size(launchSquareSizeDp)
                        .graphicsLayer {
                            val frame = dynamicFrameProvider()
                            val thumbAlpha = frame.launchThumbCrossfadeAlpha
                            if (thumbAlpha <= 0.002f) {
                                alpha = 0f
                            } else {
                                val rect = frame.innerCardRect
                                val safeW = size.width.coerceAtLeast(1f)
                                val safeH = size.height.coerceAtLeast(1f)
                                val s = maxOf(rect.width / safeW, rect.height / safeH).coerceIn(0.01f, 4f)
                                transformOrigin = TransformOrigin(0.5f, 0f)
                                translationX = rect.center.x - safeW * 0.5f
                                translationY = rect.top
                                scaleX = s
                                scaleY = s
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

            // Resting 1dp thumbnail hairline matching MiniPlayerBar at p = 0f and dissolving cleanly.
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val borderStroke = Stroke(width = 1.dp.toPx())
                        onDrawBehind {
                            val frame = dynamicFrameProvider()
                            val thumbAlpha = frame.launchThumbCrossfadeAlpha
                            if (thumbAlpha <= 0.002f) return@onDrawBehind
                            val rect = frame.innerCardRect
                            val w = rect.width.coerceAtLeast(1f)
                            val h = rect.height.coerceAtLeast(1f)
                            val crPx = frame.cardCornerPx.coerceIn(0f, minOf(w, h) * 0.5f)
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
 * Shared resting MiniPlayer title/artist/controls row rendered at crisp 1:1 scale either inside
 * Layer 2 (dynamic tall-card mode, strictly behind Layer 2.5) or Layer 3 (static / compact mode).
 */
@Composable
internal fun MorphMiniChromeLayer(
    miniData: MiniPlayerUiData,
    compactMode: Boolean,
    miniWidthDp: Dp,
    miniHeightDp: Dp,
    miniChromeStartDp: Dp,
    artworkGapDp: Dp,
    inOuterVessel: Boolean,
    isOccludedByModal: Boolean,
    frameProvider: () -> MiniPlayerMorphFrame,
    backdropDarknessProvider: () -> Float?,
    dynamicMorphFrameProvider: (() -> MiniPlayerDynamicMorphFrame?)? = null,
    progressProvider: (() -> Float)? = null,
    directionProvider: (() -> MiniPlayerMorphDirection)? = null,
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(
        modifier = Modifier
            .width(miniWidthDp)
            .height(miniHeightDp)
            .graphicsLayer {
                val frame = frameProvider()
                val dynamicFrame = if (inOuterVessel) dynamicMorphFrameProvider?.invoke() else null
                val vesselRect = dynamicFrame?.outerVesselRect ?: frame.containerRect
                val maxRowTop = (vesselRect.bottom - size.height).coerceAtLeast(vesselRect.top)
                if (inOuterVessel) {
                    val baseRowLeft = MiniPlayerDynamicChromeMath.computeMiniChromeRowLeft(
                        containerRect = vesselRect,
                        rowWidthPx = size.width,
                        isRtl = isRtl,
                    )
                    alpha = if (dynamicFrame != null) {
                        val gapPx = artworkGapDp.toPx()
                        val textStartX = MiniPlayerDynamicChromeMath.computeMiniChromeTextStartX(
                            containerRect = vesselRect,
                            rowWidthPx = size.width,
                            miniChromeStartPx = miniChromeStartDp.toPx(),
                            isRtl = isRtl,
                        )
                        MiniPlayerDynamicChromeMath.computeDynamicMiniChromeAlpha(
                            progress = progressProvider?.invoke() ?: 0f,
                            direction = directionProvider?.invoke() ?: MiniPlayerMorphDirection.COLLAPSING,
                            baseMiniChromeAlpha = frame.miniChromeAlpha,
                            innerCardRightPx = dynamicFrame.innerCardRect.right,
                            textStartX = textStartX,
                            clearanceMarginPx = MiniPlayerDynamicChromeMath.defaultClearanceMarginPx(gapPx),
                            fadeSpanPx = MiniPlayerDynamicChromeMath.defaultClearanceFadeSpanPx(gapPx),
                            innerCardLeftPx = dynamicFrame.innerCardRect.left,
                            isRtl = isRtl,
                        )
                    } else {
                        frame.miniChromeAlpha
                    }
                    translationX = baseRowLeft
                    translationY = (vesselRect.center.y - size.height * 0.5f)
                        .coerceIn(vesselRect.top, maxRowTop)
                } else {
                    val extraW = (vesselRect.width - size.width).coerceAtLeast(0f)
                    val baseRowLeft = vesselRect.left + extraW * 0.5f
                    alpha = frame.miniChromeAlpha
                    val coverClearanceShift = (
                        frame.artworkRect.right + artworkGapDp.toPx() - (baseRowLeft + miniChromeStartDp.toPx())
                        ).coerceAtLeast(0f)
                    translationX = baseRowLeft + coverClearanceShift
                    translationY = (frame.artworkRect.center.y - size.height * 0.5f)
                        .coerceIn(vesselRect.top, maxRowTop)
                }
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
 * Unclipped front dual-contrast glass contour (0.75dp dark contour + Fresnel specular ring +
 * 0.5dp contact hairline) matching [MiniPlayerBar]'s `onDrawFront` 1:1 while modulated by
 * [outerVesselAlphaProvider] in dynamic tall-card mode.
 */
@Composable
internal fun MorphVesselFrontContourLayer(
    sheetState: MiniPlayerSheetState,
    backdrop: LiquidBackdrop?,
    isDarkSurface: Boolean,
    highlightTuning: LiquidPressHighlightTuning,
    frameProvider: () -> MiniPlayerMorphFrame,
    opticalStateProvider: (MiniPlayerMorphFrame) -> MiniPlayerVesselOpticalState,
    outerVesselAlphaProvider: () -> Float,
    backdropDarknessProvider: () -> Float?,
    restingGlassTokensProvider: () -> MiniPlayerRestingGlassTokens,
    vesselRectProvider: ((MiniPlayerMorphFrame) -> Rect)? = null,
    vesselCornerProvider: ((MiniPlayerMorphFrame) -> Float)? = null,
) {
    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val f = frameProvider()
                val rect = vesselRectProvider?.invoke(f) ?: f.containerRect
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
                val contourWeight = (optical.highlightWeight * f.morphSurfaceAlpha * outerVesselAlphaProvider())
                    .coerceIn(0f, 1f)
                if (optical.vesselLayerAlpha <= 0.001f || contourWeight <= 0.002f) return@drawBehind
                val rect = vesselRectProvider?.invoke(f) ?: f.containerRect
                if (rect.width <= 2f || rect.height <= 2f) return@drawBehind
                val maxR = (minOf(rect.width, rect.height) * 0.5f).coerceAtLeast(0f)
                val cr = (vesselCornerProvider?.invoke(f) ?: f.containerCornerRadiusPx).coerceIn(0f, maxR)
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
