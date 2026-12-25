package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.cachedMochiRoundedRectangle
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.components.resolveDynamicButtonTints
import com.amplayer.navidrome.core.liquidglass.physics.drawDualContrastGlassContour
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.amplayer.navidrome.ui.navigation.AlbumZoomEditorialOverlay
import com.amplayer.navidrome.ui.navigation.HERO_BOTTOM_BLUR_MASK_ONSET_LOCAL_FRACTION
import com.amplayer.navidrome.ui.navigation.HERO_EDITORIAL_BLUR_DOWNSCALE
import com.amplayer.navidrome.ui.navigation.computeHeroBottomBlurStripLayout
import kotlin.math.roundToInt
import ui.feice.mochi.effect.mask.MochiSmoothGradient

internal const val HOME_HERO_CARD_WIDTH_DP: Float = 261f
internal const val HOME_HERO_CARD_HEIGHT_DP: Float = 348f
internal const val HOME_HERO_CARD_ASPECT_RATIO: Float = HOME_HERO_CARD_WIDTH_DP / HOME_HERO_CARD_HEIGHT_DP

internal val HomeHeroCardShape get() = cachedMochiRoundedRectangle(HomeResponsiveMetrics.PORTRAIT_CORNER_RADIUS_DP.dp)
internal val HomeArtworkCardShape get() = cachedMochiRoundedRectangle(HomeResponsiveMetrics.SQUARE_CORNER_RADIUS_DP.dp)

internal val HomeHeroEditorialBottomBlurMaskBrush: Brush = run {
    val rampStart = HERO_BOTTOM_BLUR_MASK_ONSET_LOCAL_FRACTION
    val rampEnd = 0.70f
    val rampSteps = 12
    val stops = ArrayList<Pair<Float, Color>>(rampSteps + 3).apply {
        add(0.00f to Color.Transparent)
        for (i in 0..rampSteps) {
            val t = i / rampSteps.toFloat()
            val pos = rampStart + (rampEnd - rampStart) * t
            add(pos to Color.Black.copy(alpha = MochiSmoothGradient.smoothstep(t)))
        }
        add(1.00f to Color.Black)
    }
    Brush.verticalGradient(colorStops = stops.toTypedArray())
}

private val HeroEditorialScrimBrushWithBlur: Brush = MochiSmoothGradient.vertical(
    from = Color.Transparent,
    to = Color.Black.copy(alpha = 0.68f),
    startY = 0f,
    endY = Float.POSITIVE_INFINITY,
)

private val HeroEditorialScrimBrushNoBlur: Brush = MochiSmoothGradient.vertical(
    from = Color.Transparent,
    to = Color.Black.copy(alpha = 0.86f),
    startY = 0f,
    endY = Float.POSITIVE_INFINITY,
)

private class HeroBlurStripCacheState {
    var widthPx: Int = 0
    var heightPx: Int = 0
    var painter: Painter? = null
    var blurEffect: RenderEffect? = null
    var intrinsicSize: Size = Size.Unspecified
    var halfWidthPx: Int = 0
    var halfStripHeightPx: Int = 0
    var stripHeightPx: Int = 0
    var isValid: Boolean = false
}

@Composable
internal fun HomeHeroAlbumCardBottomBlurBackdrop(
    painter: Painter,
    blurEffect: RenderEffect?,
    modifier: Modifier = Modifier,
) {
    if (blurEffect == null) return
    val blurSourceLayer = rememberGraphicsLayer()
    val maskedStripLayer = rememberGraphicsLayer()
    val cacheState = remember { HeroBlurStripCacheState() }
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val fullWidthPx = size.width.roundToInt()
                val fullHeightPx = size.height.roundToInt()
                if (fullWidthPx <= 0 || fullHeightPx <= 0) return@drawBehind
                val intrinsic = painter.intrinsicSize
                if (
                    !cacheState.isValid ||
                    cacheState.widthPx != fullWidthPx ||
                    cacheState.heightPx != fullHeightPx ||
                    cacheState.painter !== painter ||
                    cacheState.blurEffect !== blurEffect ||
                    cacheState.intrinsicSize != intrinsic
                ) {
                    val stripLayout = computeHeroBottomBlurStripLayout(fullHeightPx = fullHeightPx)
                    val halfW = (fullWidthPx * HERO_EDITORIAL_BLUR_DOWNSCALE)
                        .roundToInt()
                        .coerceAtLeast(1)
                    val halfFullH = (fullHeightPx * HERO_EDITORIAL_BLUR_DOWNSCALE)
                        .roundToInt()
                        .coerceAtLeast(1)
                    val halfStripH = (stripLayout.stripHeightPx * HERO_EDITORIAL_BLUR_DOWNSCALE)
                        .roundToInt()
                        .coerceAtLeast(1)
                    val halfChildOffsetY = stripLayout.childOffsetYPx * HERO_EDITORIAL_BLUR_DOWNSCALE

                    val dstSize = Size(halfW.toFloat(), halfFullH.toFloat())
                    val scaleFactor = if (intrinsic.isSpecified && intrinsic.width > 0f && intrinsic.height > 0f) {
                        ContentScale.Crop.computeScaleFactor(intrinsic, dstSize)
                    } else {
                        ScaleFactor(1f, 1f)
                    }
                    val drawW = if (intrinsic.isSpecified && intrinsic.width > 0f) {
                        intrinsic.width * scaleFactor.scaleX
                    } else {
                        dstSize.width
                    }
                    val drawH = if (intrinsic.isSpecified && intrinsic.height > 0f) {
                        intrinsic.height * scaleFactor.scaleY
                    } else {
                        dstSize.height
                    }
                    val dx = (dstSize.width - drawW) * 0.5f
                    val dy = halfChildOffsetY + (dstSize.height - drawH) * 0.5f

                    blurSourceLayer.compositingStrategy = LayerCompositingStrategy.Offscreen
                    blurSourceLayer.clip = true
                    blurSourceLayer.renderEffect = blurEffect
                    blurSourceLayer.record(size = IntSize(halfW, halfStripH)) {
                        with(painter) {
                            translate(left = dx, top = dy) {
                                draw(size = Size(drawW, drawH))
                            }
                        }
                    }

                    maskedStripLayer.compositingStrategy = LayerCompositingStrategy.Offscreen
                    maskedStripLayer.record(size = IntSize(halfW, halfStripH)) {
                        drawLayer(blurSourceLayer)
                        drawRect(
                            brush = HomeHeroEditorialBottomBlurMaskBrush,
                            blendMode = BlendMode.DstIn,
                        )
                    }

                    cacheState.widthPx = fullWidthPx
                    cacheState.heightPx = fullHeightPx
                    cacheState.painter = painter
                    cacheState.blurEffect = blurEffect
                    cacheState.intrinsicSize = intrinsic
                    cacheState.halfWidthPx = halfW
                    cacheState.halfStripHeightPx = halfStripH
                    cacheState.stripHeightPx = stripLayout.stripHeightPx
                    cacheState.isValid = true
                }

                if (cacheState.isValid && cacheState.halfWidthPx > 0 && cacheState.halfStripHeightPx > 0) {
                    val topY = (size.height - cacheState.stripHeightPx.toFloat()).coerceAtLeast(0f)
                    translate(left = 0f, top = topY) {
                        scale(
                            scaleX = size.width / cacheState.halfWidthPx.toFloat(),
                            scaleY = cacheState.stripHeightPx.toFloat() / cacheState.halfStripHeightPx.toFloat(),
                            pivot = Offset.Zero,
                        ) {
                            drawLayer(maskedStripLayer)
                        }
                    }
                }
            },
    )
}

@Composable
internal fun HomeHeroAlbumCardEditorialOverlay(
    overlay: AlbumZoomEditorialOverlay,
    modifier: Modifier = Modifier,
    onPlayClick: (() -> Unit)? = null,
    hasBlurBackdrop: Boolean = false,
    showPlayButton: Boolean = false,
    playContentDescription: String = stringResource(R.string.bm_home_play_album_a11y),
) {
    val typography = AmTheme.typography
    val genreStyle = remember(typography) {
        typography.subhead.copy(
            fontSize = 13.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White.copy(alpha = 0.80f),
        )
    }
    val titleStyle = remember(typography) {
        typography.headline.copy(
            fontSize = 16.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
    }
    val subtitleStyle = remember(typography) {
        typography.subhead.copy(
            fontSize = 13.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Normal,
            color = Color.White.copy(alpha = 0.82f),
        )
    }
    val scrimBrush = if (hasBlurBackdrop) {
        HeroEditorialScrimBrushWithBlur
    } else {
        HeroEditorialScrimBrushNoBlur
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(scrimBrush)
            .padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 19.dp),
    ) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (overlay.genreLabel.isNotBlank()) {
                    BasicText(
                        text = overlay.genreLabel,
                        style = genreStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicText(
                    text = overlay.title,
                    style = titleStyle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (overlay.subtitle.isNotBlank()) {
                    BasicText(
                        text = overlay.subtitle,
                        style = subtitleStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (showPlayButton) {
                Spacer(modifier = Modifier.width(10.dp))
                if (onPlayClick != null) {
                    LiquidGlassCircleButton(
                        onClick = onPlayClick,
                        contentDescription = playContentDescription,
                        size = 36.dp,
                        style = LiquidGlassStyle.ON_ARTWORK,
                        tintColor = Color.White.copy(alpha = 0.22f),
                        backdrop = null,
                    ) {
                        Image(
                            painter = rememberVectorPainter(AmIcons.Play),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(Color.White),
                            modifier = Modifier
                                .size(15.dp)
                                .offset(x = 1.dp),
                        )
                    }
                } else {
                    val env = LocalLiquidGlassEnvironment.current
                    val glassPalette = LocalLiquidGlassPalette.current
                    val highlightTuning = LocalLiquidGlassTuning.current.pressHighlight
                    val buttonTints = remember(glassPalette, env.isDark, env.defaultBrandAccent) {
                        resolveDynamicButtonTints(
                            style = LiquidGlassStyle.ON_ARTWORK,
                            tintColor = Color.White.copy(alpha = 0.22f),
                            palette = glassPalette,
                            isDark = env.isDark,
                            defaultBrandAccent = env.defaultBrandAccent,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .drawWithContent {
                                if (buttonTints.secondaryScrim.alpha > 0.001f) {
                                    drawRect(color = buttonTints.secondaryScrim)
                                }
                                drawRect(color = buttonTints.primaryFill)
                                drawContent()
                                drawDualContrastGlassContour(
                                    shape = CircleShape,
                                    isLightSurface = false,
                                    edgeBoost = 0f,
                                    tuning = highlightTuning,
                                    lightSurfaceWeight = 0f,
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = rememberVectorPainter(AmIcons.Play),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(Color.White),
                            modifier = Modifier
                                .size(15.dp)
                                .offset(x = 1.dp),
                        )
                    }
                }
            }
        }
    }
}
