package com.amplayer.navidrome.core.contextmenu

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.asPainter
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.cachedHeroPreview
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmOledBlackColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.kyant.capsule.ContinuousRoundedRectangle
import java.io.File
import kotlin.math.roundToInt
import ui.feice.mochi.shape.MochiRoundedRectangle

internal const val AM_CONTEXT_MENU_PREVIEW_ARTWORK_INSET_DP: Float = 12f
internal const val AM_CONTEXT_MENU_PREVIEW_FOOTER_HEIGHT_DP: Float = 64f
internal const val AM_CONTEXT_MENU_PREVIEW_MIN_START_SCALE: Float = 0.10f
internal const val AM_CONTEXT_MENU_PREVIEW_MAX_START_SCALE: Float = 1.80f
internal const val AM_CONTEXT_MENU_PREVIEW_TEST_TAG: String = "am_context_menu_album_preview"

internal fun computePreviewArtworkStartScale(sourceWidthPx: Float, localArtSizePx: Float): Float {
    val safeLocalArt = if (localArtSizePx.isFinite()) localArtSizePx.coerceAtLeast(1f) else 1f
    return if (sourceWidthPx.isFinite() && sourceWidthPx > 1f) {
        (sourceWidthPx / safeLocalArt).coerceIn(AM_CONTEXT_MENU_PREVIEW_MIN_START_SCALE, AM_CONTEXT_MENU_PREVIEW_MAX_START_SCALE)
    } else 1f
}

private const val PREVIEW_CARD_CORNER_DP: Float = AM_CONTEXT_MENU_PREVIEW_CARD_CORNER_DP
private val PreviewCardDarkSurface = Color(0xFF1C1C1E)
private val PreviewCardOledSurface = Color(0xFF16161A)
private val PreviewCardLightSurface = Color(0xFFFFFFFF)

private fun previewSmoothstep(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal fun computePreviewCardChromeAlpha(flightProgress: Float): Float {
    val p = if (flightProgress.isFinite()) flightProgress.coerceIn(0f, 1f) else 0f
    return previewSmoothstep(0.06f, 0.50f, p)
}

internal fun computePreviewCardHeroOverlayAlpha(flightProgress: Float): Float {
    val p = if (flightProgress.isFinite()) flightProgress.coerceIn(0f, 1f) else 0f
    return 1f - previewSmoothstep(0.00f, 0.40f, p)
}

internal fun computePreviewCardFooterAlpha(
    flightProgress: Float,
    hasHeroOverlay: Boolean = false,
): Float {
    val p = if (flightProgress.isFinite()) flightProgress.coerceIn(0f, 1f) else 0f
    return if (hasHeroOverlay) previewSmoothstep(0.50f, 0.84f, p) else previewSmoothstep(0.14f, 0.45f, p)
}

@Immutable
internal data class PreviewArtworkMorphState(
    val liveLocalHeightPx: Float,
    val cropScale: Float,
    val clipLeftPx: Float,
    val clipWidthPx: Float,
    val isPortraitMorphing: Boolean,
)

internal fun computePreviewArtworkMorphState(
    localArtSizePx: Float,
    sourceWidthPx: Float,
    sourceHeightPx: Float,
    flightProgress: Float,
): PreviewArtworkMorphState {
    val safeArtSize = if (localArtSizePx.isFinite()) localArtSizePx.coerceAtLeast(1f) else 1f
    val validSource = sourceWidthPx.isFinite() &&
        sourceHeightPx.isFinite() &&
        sourceWidthPx > 1f &&
        sourceHeightPx > 1f
    val sourceAspect = if (validSource) (sourceWidthPx / sourceHeightPx).coerceIn(0.4f, 2.5f) else 1f
    if (sourceAspect >= 0.99f) {
        return PreviewArtworkMorphState(
            liveLocalHeightPx = safeArtSize, cropScale = 1f, clipLeftPx = 0f,
            clipWidthPx = safeArtSize, isPortraitMorphing = false,
        )
    }
    val p = if (flightProgress.isFinite()) flightProgress.coerceIn(0f, 1f) else 0f
    val aspectT = previewSmoothstep(0.00f, 0.52f, p)
    val startLocalHeight = safeArtSize / sourceAspect
    val liveLocalHeight = lerp(startLocalHeight, safeArtSize, aspectT).coerceAtLeast(safeArtSize)
    val cropScale = (liveLocalHeight / safeArtSize).coerceAtLeast(1f)
    val clipWidth = (safeArtSize / cropScale).coerceIn(1f, safeArtSize)
    val clipLeft = (safeArtSize - clipWidth) * 0.5f
    return PreviewArtworkMorphState(
        liveLocalHeightPx = liveLocalHeight, cropScale = cropScale, clipLeftPx = clipLeft,
        clipWidthPx = clipWidth, isPortraitMorphing = cropScale > 1.0005f,
    )
}

/**
 * Floating elevated album preview card rendered above the detached Mochi Liquid Glass context menu.
 *
 * Performs a synchronous Coil memory-cache lookup via [SubsonicCoverRequest.cachedHeroPreview] and
 * draws the resulting [coil3.Image] directly via `asPainter(context)` on Frame 0 so the preview
 * card never flashes a placeholder frame during open or close flight. A silent `crossfadeMillis = 0`
 * [AsyncImage] upgrade is mounted only on cold-cache misses or when upgrading a `THUMBNAIL_240`
 * list/search thumbnail to [CoverArtTier.GRID_400].
 */
@Composable
internal fun ContextMenuAlbumPreviewCard(
    preview: AmContextMenuAlbumPreview,
    targetWidthDp: Dp,
    previewProgress: () -> Float,
    modifier: Modifier = Modifier,
    useDarkCards: Boolean = AmTheme.colors.isDark,
    chromeDissolveAlpha: () -> Float = { 1f },
    isArtworkHandedOff: () -> Boolean = { false },
    isOpeningProvider: () -> Boolean = { true },
) {
    val context = LocalContext.current
    val amColors = AmTheme.colors
    val palette = when {
        useDarkCards && amColors.isOled -> AmOledBlackColors
        useDarkCards -> AmDarkColors
        else -> AmLightColors
    }
    val cardSurfaceColor = when {
        useDarkCards && amColors.isOled -> PreviewCardOledSurface
        useDarkCards -> PreviewCardDarkSurface
        else -> PreviewCardLightSurface
    }
    val cardBorderColor = palette.glassBorderHighlight

    val customCoverPath = preview.customCoverFilePath?.takeIf { it.isNotBlank() }
    val coverRequest: SubsonicCoverRequest? = preview.coverRequest
    val syncCachedImage = remember(context, customCoverPath, coverRequest) {
        if (customCoverPath != null) {
            runCatching {
                val memCache = SingletonImageLoader.get(context).memoryCache
                listOf(
                    CoverArtTier.DETAIL_640,
                    CoverArtTier.GRID_400,
                    CoverArtTier.THUMBNAIL_240,
                ).firstNotNullOfOrNull { tier ->
                    memCache?.get(MemoryCache.Key("custom_artwork:${tier.name}:$customCoverPath"))?.image
                }
            }.getOrNull()
        } else {
            coverRequest?.let { req ->
                runCatching { req.cachedHeroPreview(context) }.getOrNull()
            }
        }
    }
    val syncPainter = remember(context, syncCachedImage) {
        syncCachedImage?.asPainter(context)
    }

    // Only mount a secondary AsyncImage when cold-cached or upgrading a small list thumbnail.
    val needsSilentUpgrade = if (customCoverPath != null) {
        syncCachedImage == null || coverRequest?.tier == CoverArtTier.THUMBNAIL_240
    } else {
        coverRequest != null && (
            syncCachedImage == null ||
                coverRequest.tier == CoverArtTier.THUMBNAIL_240
            )
    }
    val upgradeCoilRequest = remember(context, customCoverPath, coverRequest, needsSilentUpgrade) {
        when {
            !needsSilentUpgrade -> null
            customCoverPath != null -> {
                val cacheKey = "custom_artwork:${CoverArtTier.GRID_400.name}:$customCoverPath"
                ImageRequest.Builder(context)
                    .data(File(customCoverPath))
                    .memoryCacheKey(cacheKey)
                    .crossfade(0)
                    .build()
            }
            else -> coverRequest?.let { req ->
                val targetCover = if (req.tier == CoverArtTier.THUMBNAIL_240) {
                    req.copy(tier = CoverArtTier.GRID_400)
                } else {
                    req
                }
                targetCover.toCoilImageRequest(
                    context = context,
                    crossfadeMillis = 0,
                )
            }
        }
    }

    val density = LocalDensity.current
    val effectiveOpenStartScale = remember(
        preview.sourceArtworkBoundsInRoot,
        preview.liftedSourceBoundsInRoot,
        preview.openStartPressScale,
    ) {
        resolveHomePreviewOpenStartScale(
            restingBounds = preview.sourceArtworkBoundsInRoot,
            liftedBounds = preview.liftedSourceBoundsInRoot,
            explicitOpenStartScale = preview.openStartPressScale,
        )
    }
    val isHomeProminent = preview.style == AmContextMenuAlbumPreviewStyle.HOME_PROMINENT_SQUARE
    if (preview.style == AmContextMenuAlbumPreviewStyle.FULL_BLEED_HERO) {
        ContextMenuFullBleedHeroPreviewCard(
            preview = preview,
            targetWidthDp = targetWidthDp,
            previewProgress = previewProgress,
            palette = palette,
            cardBorderColor = cardBorderColor,
            syncPainter = syncPainter,
            upgradeCoilRequest = upgradeCoilRequest,
            modifier = modifier.graphicsLayer {
                val delta = computeHomePreviewLaunchMotionDelta(
                    flightProgress = previewProgress(),
                    isOpening = isOpeningProvider(),
                    openStartScale = effectiveOpenStartScale,
                    enableProminentOvershoot = false,
                )
                scaleX = delta.scaleMultiplier
                scaleY = delta.scaleMultiplier
                transformOrigin = TransformOrigin.Center
            },
            chromeDissolveAlpha = chromeDissolveAlpha,
            isArtworkHandedOff = isArtworkHandedOff,
        )
        return
    }
    val artworkInsetDp = if (isHomeProminent) HOME_PREVIEW_ARTWORK_INSET_DP else AM_CONTEXT_MENU_PREVIEW_ARTWORK_INSET_DP
    val sourceBounds = preview.sourceArtworkBoundsInRoot?.takeIf { !it.isEmpty && it.width > 1f && it.height > 1f }
    val sourceWidthPx = sourceBounds?.width ?: 0f
    val sourceHeightPx = sourceBounds?.height ?: 0f
    val hasHeroOverlay = preview.heroOverlayContent != null
    val startScale = remember(targetWidthDp, sourceWidthPx, density.density, artworkInsetDp) {
        val localArtSize = with(density) { targetWidthDp.toPx() - 2f * artworkInsetDp.dp.toPx() }
        computePreviewArtworkStartScale(sourceWidthPx = sourceWidthPx, localArtSizePx = localArtSize)
    }
    val sourceRadiusCompensatedDp = remember(preview.sourceCornerRadiusDp, startScale, targetWidthDp, artworkInsetDp) {
        val maxLocalRadiusDp = ((targetWidthDp.value - 2f * artworkInsetDp) * 0.5f).coerceAtLeast(0f)
        (preview.sourceCornerRadiusDp / startScale).coerceIn(0f, maxLocalRadiusDp)
    }
    val artworkShapeCache = remember { HalfDpRoundedShapeCache() }
    val morphMemo = remember { PreviewArtworkMorphMemo() }
    val artworkClipShapePool = remember { PreviewRoundedRectShapePingPong() }
    val heroOverlayClipShapePool = remember { PreviewRoundedRectShapePingPong() }

    Column(
        modifier = modifier
            .width(targetWidthDp)
            .wrapContentHeight()
            .testTag(AM_CONTEXT_MENU_PREVIEW_TEST_TAG)
            .graphicsLayer {
                if (isHomeProminent || effectiveOpenStartScale > 1.001f) {
                    val delta = computeHomePreviewLaunchMotionDelta(
                        flightProgress = previewProgress(),
                        isOpening = isOpeningProvider(),
                        openStartScale = effectiveOpenStartScale,
                        enableProminentOvershoot = isHomeProminent,
                    )
                    scaleX = delta.scaleMultiplier
                    scaleY = delta.scaleMultiplier
                    translationY = delta.extraTranslationYDp.dp.toPx()
                    transformOrigin = TransformOrigin(0.5f, 0.42f)
                }
            }
            .drawWithCache {
                val strokePx = 0.5.dp.toPx()
                val halfStroke = strokePx * 0.5f
                val stroke = Stroke(width = strokePx)
                val outerRadiusPx = PREVIEW_CARD_CORNER_DP.dp.toPx().coerceIn(0f, size.minDimension * 0.5f)
                val outerCorner = CornerRadius(outerRadiusPx, outerRadiusPx)
                val borderRadiusPx = (outerRadiusPx - halfStroke).coerceIn(0f, size.minDimension * 0.5f)
                val borderCorner = CornerRadius(borderRadiusPx, borderRadiusPx)
                val insetTopLeft = Offset(halfStroke, halfStroke)
                val insetSize = Size((size.width - strokePx).coerceAtLeast(0f), (size.height - strokePx).coerceAtLeast(0f))
                val artInsetPx = artworkInsetDp.dp.toPx()
                val localArtSize = (size.width - 2f * artInsetPx).coerceAtLeast(0f)
                val artCornerPx = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP.dp.toPx().coerceIn(0f, localArtSize * 0.5f)
                val artworkHolePath = Path().apply {
                    if (localArtSize > 0.5f) {
                        addRoundRect(RoundRect(artInsetPx, artInsetPx, artInsetPx + localArtSize, artInsetPx + localArtSize, CornerRadius(artCornerPx, artCornerPx)))
                    }
                }
                onDrawWithContent {
                    val dissolve = chromeDissolveAlpha().coerceIn(0f, 1f)
                    val handedOff = isArtworkHandedOff()
                    val chromeAlpha = computePreviewCardChromeAlpha(previewProgress()) * dissolve
                    if (chromeAlpha > 0.004f) {
                        if (handedOff && localArtSize > 0.5f) {
                            clipPath(artworkHolePath, clipOp = ClipOp.Difference) {
                                drawRoundRect(
                                    color = cardSurfaceColor,
                                    cornerRadius = outerCorner,
                                    alpha = chromeAlpha,
                                )
                            }
                        } else {
                            drawRoundRect(
                                color = cardSurfaceColor,
                                cornerRadius = outerCorner,
                                alpha = chromeAlpha,
                            )
                        }
                    }
                    drawContent()
                    if (chromeAlpha > 0.004f) {
                        drawRoundRect(
                            color = cardBorderColor,
                            topLeft = insetTopLeft,
                            size = insetSize,
                            cornerRadius = borderCorner,
                            style = stroke,
                            alpha = chromeAlpha,
                        )
                    }
                }
            },
    ) {
        Box(
            modifier = Modifier
                .zIndex(1f)
                .padding(start = artworkInsetDp.dp, top = artworkInsetDp.dp, end = artworkInsetDp.dp)
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val handedOff = isArtworkHandedOff()
                        val dissolve = chromeDissolveAlpha().coerceIn(0f, 1f)
                        val p = previewProgress().coerceIn(0f, 1f)
                        val radiusDp = lerp(sourceRadiusCompensatedDp, AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP, p)
                        val morph = morphMemo.resolve(
                            localArtSizePx = size.width,
                            sourceWidthPx = sourceWidthPx,
                            sourceHeightPx = sourceHeightPx,
                            flightProgress = p,
                        )
                        if (morph.isPortraitMorphing) {
                            transformOrigin = TransformOrigin(0.5f, 0f)
                            scaleX = morph.cropScale
                            scaleY = morph.cropScale
                            val preScaleCornerPx = (radiusDp.dp.toPx() / morph.cropScale)
                                .coerceIn(0f, minOf(morph.clipWidthPx, size.height) * 0.5f)
                            shape = artworkClipShapePool.obtain(
                                left = morph.clipLeftPx,
                                top = 0f,
                                right = morph.clipLeftPx + morph.clipWidthPx,
                                bottom = size.height,
                                cornerRadiusPx = preScaleCornerPx,
                            )
                        } else {
                            transformOrigin = TransformOrigin.Center
                            scaleX = 1f
                            scaleY = 1f
                            shape = artworkShapeCache.get(radiusDp)
                        }
                        clip = true
                        alpha = if (handedOff) 0f else dissolve
                    }
                    .background(palette.artworkPlaceholder)
                    .drawWithCache {
                        val baseStrokePx = 0.5.dp.toPx()
                        val baseHalfStroke = baseStrokePx * 0.5f
                        val baseStroke = Stroke(width = baseStrokePx)
                        val baseInsetTopLeft = Offset(baseHalfStroke, baseHalfStroke)
                        val baseInsetSize = Size(
                            width = (size.width - baseStrokePx).coerceAtLeast(0f),
                            height = (size.height - baseStrokePx).coerceAtLeast(0f),
                        )
                        var cachedPortraitStrokeBits = 0
                        var cachedPortraitStroke: Stroke? = null
                        onDrawWithContent {
                            drawContent()
                            val p = previewProgress().coerceIn(0f, 1f)
                            val borderAlpha = if (hasHeroOverlay) computePreviewCardChromeAlpha(p) else 1f
                            if (borderAlpha <= 0.004f) return@onDrawWithContent
                            val morph = morphMemo.resolve(
                                localArtSizePx = size.width,
                                sourceWidthPx = sourceWidthPx,
                                sourceHeightPx = sourceHeightPx,
                                flightProgress = p,
                            )
                            val radiusDp = lerp(sourceRadiusCompensatedDp, AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP, p)
                            if (morph.isPortraitMorphing) {
                                val strokePx = baseStrokePx / morph.cropScale
                                val strokeBits = strokePx.toRawBits()
                                val portraitStroke = cachedPortraitStroke
                                    ?.takeIf { cachedPortraitStrokeBits == strokeBits }
                                    ?: Stroke(width = strokePx).also {
                                        cachedPortraitStrokeBits = strokeBits
                                        cachedPortraitStroke = it
                                    }
                                val halfStroke = strokePx * 0.5f
                                val preScaleRadiusPx = (radiusDp.dp.toPx() / morph.cropScale - halfStroke)
                                    .coerceIn(0f, minOf(morph.clipWidthPx, size.height) * 0.5f)
                                drawRoundRect(
                                    color = palette.artworkBorder,
                                    topLeft = Offset(morph.clipLeftPx + halfStroke, halfStroke),
                                    size = Size(
                                        width = (morph.clipWidthPx - strokePx).coerceAtLeast(0f),
                                        height = (size.height - strokePx).coerceAtLeast(0f),
                                    ),
                                    cornerRadius = CornerRadius(preScaleRadiusPx, preScaleRadiusPx),
                                    style = portraitStroke,
                                    alpha = borderAlpha,
                                )
                            } else {
                                val radiusPx = (radiusDp.dp.toPx() - baseHalfStroke)
                                    .coerceIn(0f, size.minDimension * 0.5f)
                                drawRoundRect(
                                    color = palette.artworkBorder,
                                    topLeft = baseInsetTopLeft,
                                    size = baseInsetSize,
                                    cornerRadius = CornerRadius(radiusPx, radiusPx),
                                    style = baseStroke,
                                    alpha = borderAlpha,
                                )
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (syncPainter == null) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.MusicNote),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(palette.labelTertiary),
                        modifier = Modifier.size(36.dp),
                    )
                } else {
                    Image(
                        painter = syncPainter,
                        contentDescription = preview.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                if (upgradeCoilRequest != null) {
                    AsyncImage(
                        model = upgradeCoilRequest,
                        contentDescription = if (syncPainter == null) preview.title else null,
                        contentScale = ContentScale.Crop,
                        placeholder = syncPainter,
                        error = syncPainter,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            preview.heroOverlayContent?.let { overlayContent ->
                if (sourceWidthPx > 1f && sourceHeightPx > 1f) {
                    val sourceWidthDp = with(density) { sourceWidthPx.toDp() }
                    val sourceHeightDp = with(density) { sourceHeightPx.toDp() }
                    val localArtSizePx = with(density) {
                        (targetWidthDp.toPx() - 2f * artworkInsetDp.dp.toPx()).coerceAtLeast(1f)
                    }
                    // Render hero overlay at exact resting source dimensions so font scale, padding,
                    // ellipsis cutoff, bottom blur strip, and play button match the resting card 1:1
                    // at flightProgress == 0 while fading smoothly out on open and back in on close.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .wrapContentSize(align = Alignment.TopStart, unbounded = true)
                            .size(width = sourceWidthDp, height = sourceHeightDp)
                            .graphicsLayer {
                                val handedOff = isArtworkHandedOff()
                                val dissolve = chromeDissolveAlpha().coerceIn(0f, 1f)
                                val p = previewProgress().coerceIn(0f, 1f)
                                val overlayAlpha = if (handedOff) {
                                    0f
                                } else {
                                    computePreviewCardHeroOverlayAlpha(p) * dissolve
                                }
                                if (overlayAlpha <= 0.004f) {
                                    alpha = 0f
                                    clip = false
                                    return@graphicsLayer
                                }
                                val morph = morphMemo.resolve(
                                    localArtSizePx = localArtSizePx,
                                    sourceWidthPx = sourceWidthPx,
                                    sourceHeightPx = sourceHeightPx,
                                    flightProgress = p,
                                )
                                val boxW = size.width.coerceAtLeast(1f)
                                val boxH = size.height.coerceAtLeast(1f)
                                val overlayScale = (localArtSizePx / boxW).coerceIn(0.05f, 4f)
                                val clipH = (morph.liveLocalHeightPx / overlayScale).coerceIn(1f, boxH)
                                val clipTop = (boxH - clipH).coerceAtLeast(0f)
                                val radiusDp = lerp(
                                    sourceRadiusCompensatedDp,
                                    AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                                    p,
                                )
                                val preScaleCornerPx = (radiusDp.dp.toPx() / overlayScale)
                                    .coerceIn(0f, minOf(boxW, clipH) * 0.5f)
                                transformOrigin = TransformOrigin(0f, 1f)
                                translationX = 0f
                                translationY = morph.liveLocalHeightPx - boxH
                                scaleX = overlayScale
                                scaleY = overlayScale
                                shape = heroOverlayClipShapePool.obtain(
                                    left = 0f,
                                    top = clipTop,
                                    right = boxW,
                                    bottom = boxH,
                                    cornerRadiusPx = preScaleCornerPx,
                                )
                                clip = true
                                alpha = overlayAlpha
                            },
                    ) {
                        overlayContent(syncPainter, previewProgress, chromeDissolveAlpha)
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = computePreviewCardFooterAlpha(previewProgress(), hasHeroOverlay) *
                        chromeDissolveAlpha().coerceIn(0f, 1f)
                }
                .padding(
                    start = artworkInsetDp.dp,
                    top = if (isHomeProminent) 12.dp else 8.dp,
                    end = artworkInsetDp.dp,
                    bottom = if (isHomeProminent) 16.dp else 12.dp,
                ),
        ) {
            BasicText(
                text = preview.title,
                style = AmTheme.typography.headline.copy(
                    fontSize = if (isHomeProminent) 16.sp else 15.sp,
                    lineHeight = if (isHomeProminent) 21.sp else 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.labelPrimary,
                ),
                maxLines = if (isHomeProminent) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (preview.subtitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(if (isHomeProminent) 3.dp else 2.dp))
                BasicText(
                    text = preview.subtitle,
                    style = AmTheme.typography.subhead.copy(
                        fontSize = if (isHomeProminent) 14.sp else 13.sp,
                        lineHeight = if (isHomeProminent) 18.sp else 17.sp,
                        fontWeight = FontWeight.Normal,
                        color = palette.labelSecondary,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ContextMenuFullBleedHeroPreviewCard(
    preview: AmContextMenuAlbumPreview,
    targetWidthDp: Dp,
    previewProgress: () -> Float,
    palette: com.amplayer.navidrome.core.designsystem.theme.AmColors,
    cardBorderColor: Color,
    syncPainter: androidx.compose.ui.graphics.painter.Painter?,
    upgradeCoilRequest: coil3.request.ImageRequest?,
    modifier: Modifier = Modifier,
    chromeDissolveAlpha: () -> Float = { 1f },
    isArtworkHandedOff: () -> Boolean = { false },
) {
    val density = LocalDensity.current
    val aspectRatio = remember(preview.artworkAspectRatio, preview.sourceArtworkBoundsInRoot) {
        resolvePreviewArtworkAspectRatio(
            preview = preview,
            sourceBoundsInWindow = preview.sourceArtworkBoundsInRoot,
        )
    }
    val startScale = remember(targetWidthDp, preview.sourceArtworkBoundsInRoot, density.density) {
        val targetW = with(density) { targetWidthDp.toPx() }
        val srcW = preview.sourceArtworkBoundsInRoot?.takeIf { !it.isEmpty }?.width ?: 0f
        computePreviewArtworkStartScale(sourceWidthPx = srcW, localArtSizePx = targetW)
    }
    val sourceRadiusCompensatedDp = remember(preview.sourceCornerRadiusDp, startScale, targetWidthDp) {
        val maxLocalRadiusDp = (targetWidthDp.value * 0.5f).coerceAtLeast(0f)
        (preview.sourceCornerRadiusDp / startScale).coerceIn(0f, maxLocalRadiusDp)
    }
    val artworkShapeCache = remember { HalfDpRoundedShapeCache() }
    val morphMemo = remember { PreviewArtworkMorphMemo() }
    val artworkClipShapePool = remember { PreviewRoundedRectShapePingPong() }
    val heroOverlayClipShapePool = remember { PreviewRoundedRectShapePingPong() }

    Box(
        modifier = modifier
            .width(targetWidthDp)
            .aspectRatio(aspectRatio)
            .testTag(AM_CONTEXT_MENU_PREVIEW_TEST_TAG)
            .graphicsLayer {
                val p = previewProgress().coerceIn(0f, 1f)
                val radiusDp = lerp(sourceRadiusCompensatedDp, PREVIEW_CARD_CORNER_DP, p)
                shape = artworkShapeCache.get(radiusDp)
                clip = true
            }
            .drawWithCache {
                val strokePx = 0.5.dp.toPx()
                val halfStroke = strokePx * 0.5f
                val stroke = Stroke(width = strokePx)
                val insetTopLeft = Offset(halfStroke, halfStroke)
                val insetSize = Size(
                    width = (size.width - strokePx).coerceAtLeast(0f),
                    height = (size.height - strokePx).coerceAtLeast(0f),
                )
                onDrawWithContent {
                    drawContent()
                    val dissolve = chromeDissolveAlpha().coerceIn(0f, 1f)
                    val p = previewProgress().coerceIn(0f, 1f)
                    val borderAlpha = computePreviewCardChromeAlpha(p) * dissolve
                    if (borderAlpha > 0.004f) {
                        val radiusDp = lerp(sourceRadiusCompensatedDp, PREVIEW_CARD_CORNER_DP, p)
                        val radiusPx = (radiusDp.dp.toPx() - halfStroke).coerceIn(0f, size.minDimension * 0.5f)
                        drawRoundRect(
                            color = cardBorderColor,
                            topLeft = insetTopLeft,
                            size = insetSize,
                            cornerRadius = CornerRadius(radiusPx, radiusPx),
                            style = stroke,
                            alpha = borderAlpha,
                        )
                    }
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val handedOff = isArtworkHandedOff()
                    val dissolve = chromeDissolveAlpha().coerceIn(0f, 1f)
                    alpha = if (handedOff) 0f else dissolve
                }
                .background(palette.artworkPlaceholder),
            contentAlignment = Alignment.Center,
        ) {
            if (syncPainter == null) {
                Image(
                    painter = rememberVectorPainter(AmIcons.MusicNote),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(palette.labelTertiary),
                    modifier = Modifier.size(54.dp),
                )
            } else {
                Image(
                    painter = syncPainter,
                    contentDescription = preview.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            if (upgradeCoilRequest != null) {
                AsyncImage(
                    model = upgradeCoilRequest,
                    contentDescription = if (syncPainter == null) preview.title else null,
                    contentScale = ContentScale.Crop,
                    placeholder = syncPainter,
                    error = syncPainter,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        preview.heroOverlayContent?.let { overlayContent ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = chromeDissolveAlpha().coerceIn(0f, 1f)
                    },
            ) {
                overlayContent(syncPainter, previewProgress, chromeDissolveAlpha)
            }
        }
    }
}

internal class PreviewArtworkMorphMemo {
    private var slot0Valid: Boolean = false
    private var slot0ArtSizeBits: Int = 0
    private var slot0SourceWBits: Int = 0
    private var slot0SourceHBits: Int = 0
    private var slot0ProgressBits: Int = 0
    private var slot0ProgressInvariant: Boolean = false
    private var slot0State: PreviewArtworkMorphState? = null

    private var slot1Valid: Boolean = false
    private var slot1ArtSizeBits: Int = 0
    private var slot1SourceWBits: Int = 0
    private var slot1SourceHBits: Int = 0
    private var slot1ProgressBits: Int = 0
    private var slot1ProgressInvariant: Boolean = false
    private var slot1State: PreviewArtworkMorphState? = null

    private var nextEvictSlot: Int = 0

    fun resolve(
        localArtSizePx: Float,
        sourceWidthPx: Float,
        sourceHeightPx: Float,
        flightProgress: Float,
    ): PreviewArtworkMorphState {
        val artBits = localArtSizePx.toRawBits()
        val srcWBits = sourceWidthPx.toRawBits()
        val srcHBits = sourceHeightPx.toRawBits()
        val progBits = flightProgress.toRawBits()

        val s0 = slot0State
        if (slot0Valid &&
            s0 != null &&
            slot0ArtSizeBits == artBits &&
            slot0SourceWBits == srcWBits &&
            slot0SourceHBits == srcHBits &&
            (slot0ProgressInvariant || slot0ProgressBits == progBits)
        ) {
            return s0
        }
        val s1 = slot1State
        if (slot1Valid &&
            s1 != null &&
            slot1ArtSizeBits == artBits &&
            slot1SourceWBits == srcWBits &&
            slot1SourceHBits == srcHBits &&
            (slot1ProgressInvariant || slot1ProgressBits == progBits)
        ) {
            return s1
        }

        val validSource = sourceWidthPx.isFinite() &&
            sourceHeightPx.isFinite() &&
            sourceWidthPx > 1f &&
            sourceHeightPx > 1f
        val sourceAspect = if (validSource) (sourceWidthPx / sourceHeightPx).coerceIn(0.4f, 2.5f) else 1f
        val isProgressInvariant = sourceAspect >= 0.99f
        val computed = computePreviewArtworkMorphState(
            localArtSizePx = localArtSizePx,
            sourceWidthPx = sourceWidthPx,
            sourceHeightPx = sourceHeightPx,
            flightProgress = flightProgress,
        )

        val targetSlot = when {
            slot0Valid && slot0ArtSizeBits == artBits -> 0
            slot1Valid && slot1ArtSizeBits == artBits -> 1
            !slot0Valid -> 0
            !slot1Valid -> 1
            else -> nextEvictSlot.also { nextEvictSlot = it xor 1 }
        }
        if (targetSlot == 0) {
            slot0Valid = true
            slot0ArtSizeBits = artBits
            slot0SourceWBits = srcWBits
            slot0SourceHBits = srcHBits
            slot0ProgressBits = progBits
            slot0ProgressInvariant = isProgressInvariant
            slot0State = computed
        } else {
            slot1Valid = true
            slot1ArtSizeBits = artBits
            slot1SourceWBits = srcWBits
            slot1SourceHBits = srcHBits
            slot1ProgressBits = progBits
            slot1ProgressInvariant = isProgressInvariant
            slot1State = computed
        }
        return computed
    }
}

/**
 * Mutable per-slot rounded-rect [Shape] paired exclusively with [PreviewRoundedRectShapePingPong].
 *
 * Intentionally omits `@Immutable` and uses reference identity (`===`) so toggling between the
 * two ping-pong instances guarantees `oldShape != newShape` whenever geometry changes, while
 * unchanged frames reuse the cached clip outline with zero per-frame allocation.
 */
internal class MutablePreviewRoundedRectShape : Shape {
    private var left: Float = 0f
    private var top: Float = 0f
    private var right: Float = 1f
    private var bottom: Float = 1f
    private var cornerRadiusPx: Float = 0f

    fun update(left: Float, top: Float, right: Float, bottom: Float, cornerRadiusPx: Float) {
        this.left = left
        this.top = top
        this.right = right
        this.bottom = bottom
        this.cornerRadiusPx = cornerRadiusPx
    }

    override fun createOutline(
        size: Size, layoutDirection: LayoutDirection, density: Density,
    ): Outline {
        val w = (right - left).coerceAtLeast(1f)
        val h = (bottom - top).coerceAtLeast(1f)
        val r = cornerRadiusPx.coerceIn(0f, minOf(w, h) * 0.5f)
        return if (r <= 0.5f) {
            Outline.Rectangle(Rect(left, top, left + w, top + h))
        } else {
            Outline.Rounded(RoundRect(left, top, left + w, top + h, CornerRadius(r, r)))
        }
    }
}

internal class PreviewRoundedRectShapePingPong {
    private val slot0 = MutablePreviewRoundedRectShape()
    private val slot1 = MutablePreviewRoundedRectShape()
    private var activeIndex: Int = 0
    private var initialized: Boolean = false
    private var cachedLeftBits: Int = 0
    private var cachedTopBits: Int = 0
    private var cachedRightBits: Int = 0
    private var cachedBottomBits: Int = 0
    private var cachedRadiusBits: Int = 0

    fun obtain(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        cornerRadiusPx: Float,
    ): Shape {
        val leftBits = left.toRawBits()
        val topBits = top.toRawBits()
        val rightBits = right.toRawBits()
        val bottomBits = bottom.toRawBits()
        val radiusBits = cornerRadiusPx.toRawBits()
        if (initialized &&
            cachedLeftBits == leftBits &&
            cachedTopBits == topBits &&
            cachedRightBits == rightBits &&
            cachedBottomBits == bottomBits &&
            cachedRadiusBits == radiusBits
        ) {
            return if (activeIndex == 0) slot0 else slot1
        }
        val nextIndex = if (!initialized) 0 else activeIndex xor 1
        val target = if (nextIndex == 0) slot0 else slot1
        target.update(left, top, right, bottom, cornerRadiusPx)
        activeIndex = nextIndex
        initialized = true
        cachedLeftBits = leftBits
        cachedTopBits = topBits
        cachedRightBits = rightBits
        cachedBottomBits = bottomBits
        cachedRadiusBits = radiusBits
        return target
    }
}

internal class HalfDpRoundedShapeCache {
    private val cache = HashMap<Int, ContinuousRoundedRectangle>(32)

    fun get(radiusDp: Float): ContinuousRoundedRectangle {
        val bucket = (radiusDp.coerceAtLeast(0f) * 2f).roundToInt()
        return cache.getOrPut(bucket) { MochiRoundedRectangle((bucket * 0.5f).dp) }
    }
}
