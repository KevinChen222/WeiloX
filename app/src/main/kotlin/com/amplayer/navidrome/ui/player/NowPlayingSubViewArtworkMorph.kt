package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import com.amplayer.navidrome.core.designsystem.components.AmGaussianShadowPainter
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.components.computeAmbientShadowAlpha
import com.amplayer.navidrome.core.designsystem.components.computeArtworkDropShadowParams
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.LocalNowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.cover.NowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.cachedHeroPreview
import com.amplayer.navidrome.core.designsystem.cover.rememberLiveNowPlayingCoverPainter
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.artwork.LocalNowPlayingAnimatedHandoffProgress
import ui.feice.mochi.shape.MochiRoundedRectangle

/**
 * Pure, direction-independent cover geometry and continuous shadow interpolation math for
 * portrait Now Playing sub-view transitions (`Controls <-> Lyrics / Queue`).
 *
 * Mirrors `UnifiedMiniPlayerHost`'s `smoothstep((p - 0.08f) / 0.88f)` shadow curve on
 * `coverProgress = 1f - detailProgress`, converging to exact 1:1 resting `AmNowPlayingArtwork`
 * Gaussian drop shadow and colored ambient glow parity by `coverProgress = 0.96f` — strictly ahead
 * of the sub-pixel `0.9995f` morph-to-hero draw-phase handoff so arrival and departure have zero
 * visual pop.
 */
internal object NowPlayingSubViewCoverShadowMath {

    /** Cover progress at which shadow begins blooming out from the flat `58dp` compact thumbnail. */
    const val SHADOW_RAMP_START_PROGRESS: Float = 0.08f

    /** Cover progress at which shadow reaches full `1.0f` resting hero parity before handoff. */
    const val SHADOW_RAMP_END_PROGRESS: Float = 0.96f

    /** Spring settle threshold for `detailProgress`, strictly tighter than [MORPH_MOUNT_EPSILON]. */
    const val SUBVIEW_TRANSITION_VISIBILITY_THRESHOLD: Float = 0.00002f

    /**
     * Mount envelope `[0.00003f, 0.99997f]` keeping the morph layers composed across the
     * [MORPH_HANDOFF_EPSILON] boundary so visibility hands off strictly in the draw phase without
     * triggering recomposition or unmount on the handoff frame.
     */
    const val MORPH_MOUNT_EPSILON: Float = 0.00003f

    /**
     * Sub-tenth-pixel detail progress band `[0.00005f, 0.99995f]` owned by the flying morph cover
     * and shadow layers (`<= 0.06px` residual span even on 1440p at full hero width).
     */
    const val MORPH_HANDOFF_EPSILON: Float = 0.00005f

    /** Cover progress range across which Controls chrome fades in to solid `1.0f` before handoff. */
    const val CONTROLS_CHROME_FADE_START: Float = 0.06f
    const val CONTROLS_CHROME_FADE_END: Float = 0.92f

    const val HERO_PLAYING_SCALE: Float = 1.0f
    const val HERO_PAUSED_SCALE: Float = 0.78f
    const val HERO_CORNER_DP: Float = AmArtworkRadii.DetailHeroDp
    const val COMPACT_CORNER_DP: Float = AmArtworkRadii.QueueThumbDp
    const val HERO_BORDER_ALPHA: Float = 0.10f
    const val COMPACT_BORDER_ALPHA: Float = 0.14f
    const val HERO_BORDER_WIDTH_DP: Float = 1f
    const val COMPACT_BORDER_WIDTH_DP: Float = 1f
    const val AMBIENT_PAUSED_SCALE: Float = 0.74f
    const val AMBIENT_PLAYING_SCALE: Float = 1.12f
    const val AMBIENT_ASPECT_Y_FACTOR: Float = 0.94f
    const val AMBIENT_PAUSED_OFFSET_Y_DP: Float = 4f
    const val AMBIENT_PLAYING_OFFSET_Y_DP: Float = 12f

    @Immutable
    data class ShadowFrame(
        val shadowT: Float,
        val dropAlpha: Float,
        val dropSpreadDp: Float,
        val dropOffsetYDp: Float,
        val ambientAlpha: Float,
        val ambientScaleX: Float,
        val ambientScaleY: Float,
        val ambientOffsetYDp: Float,
    )

    @Immutable
    data class CoverGeometryFrame(
        val rect: Rect,
        val cornerDp: Float,
        val borderAlpha: Float,
        val borderWidthDp: Float,
        val widthFractionOfHero: Float,
        val heightFractionOfHero: Float,
    )

    fun coverProgressFromDetailProgress(detailProgress: Float): Float {
        if (!detailProgress.isFinite()) return 1f
        return (1f - detailProgress.coerceIn(0f, 1f)).coerceIn(0f, 1f)
    }

    fun isMorphingDetailProgress(detailProgress: Float): Boolean {
        if (!detailProgress.isFinite()) return false
        return detailProgress in MORPH_HANDOFF_EPSILON..(1f - MORPH_HANDOFF_EPSILON)
    }

    /**
     * Keeps the flying morph layers mounted across the entire spring animation (including the
     * [MORPH_HANDOFF_EPSILON] handoff frame and underdamped tail) and pre-mounts them on frame 0
     * when a sub-view toggle starts, so the visibility swap happens atomically in the draw phase
     * with zero recomposition and unmounts cleanly once settled while already invisible.
     */
    fun shouldMountMorphLayers(
        detailProgress: Float,
        isTargetControls: Boolean,
        isAnimating: Boolean = false,
    ): Boolean {
        if (!detailProgress.isFinite()) return false
        if (isAnimating) return true
        val p = detailProgress.coerceIn(0f, 1f)
        if (p in MORPH_MOUNT_EPSILON..(1f - MORPH_MOUNT_EPSILON)) return true
        return if (isTargetControls) {
            p > MORPH_MOUNT_EPSILON
        } else {
            p < (1f - MORPH_MOUNT_EPSILON)
        }
    }

    /**
     * Opacity curve for the portrait Controls layer (`NowPlayingControlsView`), settling to exact
     * `1.0f` by [CONTROLS_CHROME_FADE_END] (`0.92f`) so HWUI drops any translucent offscreen FBO
     * well before the cover hands off at `coverProgress = 0.9995f`.
     */
    fun computeControlsChromeAlpha(coverProgress: Float): Float {
        if (!coverProgress.isFinite()) return 1f
        val span = (CONTROLS_CHROME_FADE_END - CONTROLS_CHROME_FADE_START).coerceAtLeast(1e-4f)
        return ((coverProgress.coerceIn(0f, 1f) - CONTROLS_CHROME_FADE_START) / span).coerceIn(0f, 1f)
    }

    /**
     * C1-continuous smoothstep progression (`0f..1f`) matching `UnifiedMiniPlayerHost`'s flying
     * cover shadow curve across `coverProgress in [0.08f, 0.96f]`.
     */
    fun computeShadowProgress(coverProgress: Float): Float {
        if (!coverProgress.isFinite()) return 1f
        val p = coverProgress.coerceIn(0f, 1f)
        val span = (SHADOW_RAMP_END_PROGRESS - SHADOW_RAMP_START_PROGRESS).coerceAtLeast(1e-4f)
        val t = ((p - SHADOW_RAMP_START_PROGRESS) / span).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Computes exact draw-phase Gaussian drop shadow and colored ambient glow parameters for
     * [coverProgress] (`0f` = compact top-left thumbnail, `1f` = resting hero cover).
     *
     * Accounts for `AmNowPlayingArtwork`'s `breathScale` (`1.0f` playing, `0.78f` paused) on the
     * drop shadow's screen-space blur spread and vertical offset so both playing and paused states
     * hand off with zero delta.
     */
    fun computeShadowFrame(
        coverProgress: Float,
        isPlaying: Boolean,
        expandProgress: Float = 1f,
    ): ShadowFrame {
        val shadowT = computeShadowProgress(coverProgress)
        val breathFraction = if (isPlaying) 1f else 0f
        val heroVisualScale = if (isPlaying) HERO_PLAYING_SCALE else HERO_PAUSED_SCALE
        val safeExpand = if (expandProgress.isFinite()) expandProgress.coerceIn(0f, 1f) else 1f
        val targetDrop = computeArtworkDropShadowParams(
            breathFraction = breathFraction,
            expandProgress = safeExpand,
            shadowStrength = 1f,
        )
        val targetAmbientAlpha = computeAmbientShadowAlpha(
            breathFraction = breathFraction,
            expandProgress = safeExpand,
        )
        val ambientBaseScale = lerp(AMBIENT_PAUSED_SCALE, AMBIENT_PLAYING_SCALE, breathFraction)
        val targetAmbientOffsetYDp = lerp(
            AMBIENT_PAUSED_OFFSET_Y_DP,
            AMBIENT_PLAYING_OFFSET_Y_DP,
            breathFraction,
        )
        return ShadowFrame(
            shadowT = shadowT,
            dropAlpha = (targetDrop.alpha * shadowT).coerceIn(0f, 1f),
            dropSpreadDp = (targetDrop.spreadDp * heroVisualScale * shadowT).coerceAtLeast(0f),
            dropOffsetYDp = (targetDrop.offsetYDp * heroVisualScale * shadowT).coerceAtLeast(0f),
            ambientAlpha = (targetAmbientAlpha * shadowT).coerceIn(0f, 1f),
            ambientScaleX = ambientBaseScale,
            ambientScaleY = ambientBaseScale * AMBIENT_ASPECT_Y_FACTOR,
            ambientOffsetYDp = (targetAmbientOffsetYDp * shadowT).coerceAtLeast(0f),
        )
    }

    fun computeCoverGeometry(
        coverProgress: Float,
        heroRect: Rect,
        compactRect: Rect,
        stageOriginInRoot: Offset,
        isPlaying: Boolean,
    ): CoverGeometryFrame {
        val cp = if (coverProgress.isFinite()) coverProgress.coerceIn(0f, 1f) else 1f
        val detailP = 1f - cp
        val heroVisualScale = if (isPlaying) HERO_PLAYING_SCALE else HERO_PAUSED_SCALE
        val heroW = (heroRect.width * heroVisualScale).coerceAtLeast(1f)
        val heroH = (heroRect.height * heroVisualScale).coerceAtLeast(1f)
        val heroLeft = heroRect.center.x - heroW * 0.5f
        val heroTop = heroRect.center.y - heroH * 0.5f

        val curLeft = lerp(heroLeft, compactRect.left, detailP) - stageOriginInRoot.x
        val curTop = lerp(heroTop, compactRect.top, detailP) - stageOriginInRoot.y
        val curW = lerp(heroW, compactRect.width, detailP).coerceAtLeast(1f)
        val curH = lerp(heroH, compactRect.height, detailP).coerceAtLeast(1f)
        val cornerDp = lerp(HERO_CORNER_DP * heroVisualScale, COMPACT_CORNER_DP, detailP)
        val borderAlpha = lerp(HERO_BORDER_ALPHA, COMPACT_BORDER_ALPHA, detailP)
        val borderWidthDp = lerp(HERO_BORDER_WIDTH_DP * heroVisualScale, COMPACT_BORDER_WIDTH_DP, detailP)

        return CoverGeometryFrame(
            rect = Rect(curLeft, curTop, curLeft + curW, curTop + curH),
            cornerDp = cornerDp,
            borderAlpha = borderAlpha,
            borderWidthDp = borderWidthDp,
            widthFractionOfHero = (curW / heroW).coerceAtLeast(0.01f),
            heightFractionOfHero = (curH / heroH).coerceAtLeast(0.01f),
        )
    }
}

/**
 * G2 continuous-curvature (`MochiRoundedRectangle`) clip in stage pixel coordinates matching
 * `AmNowPlayingArtwork`'s `AmShapes.ArtworkHero` curve 1:1 so all four corners hand off with zero
 * curvature snap while keeping 120Hz motion strictly in the draw phase.
 */
@Immutable
internal data class SubViewMorphArtworkShape(
    private val rect: Rect,
    private val cornerRadiusDp: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val w = rect.width.coerceAtLeast(1f)
        val h = rect.height.coerceAtLeast(1f)
        val maxR = minOf(w, h) * 0.5f
        val rPx = with(density) { cornerRadiusDp.dp.toPx() }.coerceIn(0f, maxR)
        if (rPx <= 0.5f) {
            return Outline.Rectangle(Rect(rect.left, rect.top, rect.left + w, rect.top + h))
        }
        val baseOutline = MochiRoundedRectangle(cornerRadiusDp.dp).createOutline(
            size = Size(w, h), layoutDirection = layoutDirection, density = density,
        )
        return when (baseOutline) {
            is Outline.Generic -> {
                // MochiContinuity quantizes outline extents to 0.5px increments for LRU caching;
                // rescale back to exact (w, h) so sub-pixel right/bottom edges never step at handoff.
                val qW = ((w * 2f).roundToInt().coerceAtLeast(1)) * 0.5f
                val qH = ((h * 2f).roundToInt().coerceAtLeast(1)) * 0.5f
                val translated = Path().apply {
                    addPath(baseOutline.path)
                    if (w != qW || h != qH) {
                        transform(Matrix().apply { scale(x = w / qW, y = h / qH) })
                    }
                    translate(rect.topLeft)
                }
                Outline.Generic(translated)
            }
            is Outline.Rounded -> Outline.Rounded(
                RoundRect(
                    left = rect.left,
                    top = rect.top,
                    right = rect.left + w,
                    bottom = rect.top + h,
                    topLeftCornerRadius = baseOutline.roundRect.topLeftCornerRadius,
                    topRightCornerRadius = baseOutline.roundRect.topRightCornerRadius,
                    bottomRightCornerRadius = baseOutline.roundRect.bottomRightCornerRadius,
                    bottomLeftCornerRadius = baseOutline.roundRect.bottomLeftCornerRadius,
                ),
            )
            is Outline.Rectangle -> Outline.Rectangle(
                Rect(
                    left = rect.left,
                    top = rect.top,
                    right = rect.left + w,
                    bottom = rect.top + h,
                ),
            )
        }
    }
}

/**
 * Draw-phase continuous shadow layer (colored ambient halo + analytical Gaussian drop shadow) for
 * the flying sub-view morph cover. Reads [coverProgressProvider] and [isMorphingProvider] strictly
 * inside `graphicsLayer` and `drawBehind` so 120Hz transitions and the handoff frame cause zero
 * recompositions.
 */
@Composable
internal fun NowPlayingSubViewArtworkShadowLayer(
    coverProgressProvider: () -> Float,
    expandProgressProvider: () -> Float,
    visibleForSheetProvider: () -> Boolean,
    heroRect: Rect,
    compactRect: Rect,
    stageOriginInRoot: Offset,
    isPlaying: Boolean,
    shadowColor: Color,
    isMorphingProvider: () -> Boolean = { true },
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val animatedHandoffProvider = LocalNowPlayingAnimatedHandoffProgress.current
    val heroWidthDp = with(density) { heroRect.width.coerceAtLeast(1f).toDp() }
    val heroHeightDp = with(density) { heroRect.height.coerceAtLeast(1f).toDp() }
    val shadowColorStops = remember(shadowColor) {
        arrayOf(
            0.00f to shadowColor.copy(alpha = 0.78f),
            0.35f to shadowColor.copy(alpha = 0.44f),
            0.68f to shadowColor.copy(alpha = 0.12f),
            0.88f to shadowColor.copy(alpha = 0.03f),
            1.00f to Color.Transparent,
        )
    }
    val gaussianShadowPainter = remember { AmGaussianShadowPainter() }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopStart,
    ) {
        // 1. Colored diffuse ambient halo (cached RadialGradient brush, zero per-frame allocation)
        Box(
            modifier = Modifier
                .size(width = heroWidthDp, height = heroHeightDp)
                .graphicsLayer {
                    val dynamicActive = (animatedHandoffProvider?.invoke() ?: 0f) > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD
                    if (!visibleForSheetProvider() || !isMorphingProvider() || dynamicActive) {
                        alpha = 0f
                        return@graphicsLayer
                    }
                    val cp = coverProgressProvider()
                    val shadow = NowPlayingSubViewCoverShadowMath.computeShadowFrame(
                        coverProgress = cp,
                        isPlaying = isPlaying,
                        expandProgress = expandProgressProvider(),
                    )
                    if (shadow.ambientAlpha <= 0.002f) {
                        alpha = 0f
                        return@graphicsLayer
                    }
                    val geom = NowPlayingSubViewCoverShadowMath.computeCoverGeometry(
                        coverProgress = cp,
                        heroRect = heroRect,
                        compactRect = compactRect,
                        stageOriginInRoot = stageOriginInRoot,
                        isPlaying = isPlaying,
                    )
                    transformOrigin = TransformOrigin.Center
                    translationX = geom.rect.center.x - size.width * 0.5f
                    translationY = geom.rect.center.y - size.height * 0.5f + shadow.ambientOffsetYDp.dp.toPx()
                    scaleX = shadow.ambientScaleX * geom.widthFractionOfHero
                    scaleY = shadow.ambientScaleY * geom.heightFractionOfHero
                    alpha = shadow.ambientAlpha
                }
                .drawWithCache {
                    val radius = size.maxDimension * 0.63f
                    val center = Offset(size.width * 0.5f, size.height * 0.54f)
                    val brush = Brush.radialGradient(
                        colorStops = shadowColorStops,
                        center = center,
                        radius = radius,
                    )
                    onDrawBehind {
                        drawCircle(
                            brush = brush,
                            radius = radius,
                            center = center,
                        )
                    }
                },
        )

        // 2. Single-pass analytical Gaussian rounded-rectangle drop shadow matching AmNowPlayingArtwork
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val dynamicActive = (animatedHandoffProvider?.invoke() ?: 0f) > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD
                    if (!visibleForSheetProvider() || !isMorphingProvider() || dynamicActive) return@drawBehind
                    val cp = coverProgressProvider()
                    val shadow = NowPlayingSubViewCoverShadowMath.computeShadowFrame(
                        coverProgress = cp,
                        isPlaying = isPlaying,
                        expandProgress = expandProgressProvider(),
                    )
                    if (shadow.dropAlpha <= 0.002f) return@drawBehind
                    val geom = NowPlayingSubViewCoverShadowMath.computeCoverGeometry(
                        coverProgress = cp,
                        heroRect = heroRect,
                        compactRect = compactRect,
                        stageOriginInRoot = stageOriginInRoot,
                        isPlaying = isPlaying,
                    )
                    gaussianShadowPainter.draw(
                        drawScope = this,
                        rect = geom.rect,
                        cornerRadiusPx = geom.cornerDp.dp.toPx(),
                        blurRadiusPx = shadow.dropSpreadDp.dp.toPx(),
                        offsetYPx = shadow.dropOffsetYDp.dp.toPx(),
                        alpha = shadow.dropAlpha,
                    )
                },
        )
    }
}

/**
 * Draw-phase flying album cover layer for portrait sub-view transitions (`Controls <-> Lyrics / Queue`).
 * Uses the exact unscaled resting hero frame size with uniform GPU scaling and G2
 * `MochiRoundedRectangle` clip + hairline outline so both playing (`1.0f`) and paused (`0.78f`)
 * endpoints match `AmNowPlayingArtwork` pixel-for-pixel at handoff.
 */
@Composable
internal fun NowPlayingSubViewArtworkCoverLayer(
    currentSong: Song?,
    coverProgressProvider: () -> Float,
    visibleForSheetProvider: () -> Boolean,
    heroRect: Rect,
    compactRect: Rect,
    stageOriginInRoot: Offset,
    isPlaying: Boolean,
    isMorphingProvider: () -> Boolean = { true },
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val colors = AmTheme.colors
    val animatedHandoffProvider = LocalNowPlayingAnimatedHandoffProgress.current
    // Size the inner artwork box to the unscaled resting hero frame so GPU scaling matches
    // AmNowPlayingArtwork's breathScale sampling (1.0f playing / 0.78f paused) with zero rounding drift.
    val baseWidthDp = with(density) { heroRect.width.coerceAtLeast(1f).toDp() }
    val baseHeightDp = with(density) { heroRect.height.coerceAtLeast(1f).toDp() }

    val liveCoverHolder = LocalNowPlayingLiveCoverPainterHolder.current
    val heroRequest = remember(currentSong) { currentSong?.let { SubsonicCoverRequest.from(it, CoverArtTier.ORIGINAL) } }
    val preview = remember(context, heroRequest) { heroRequest?.cachedHeroPreview(context) }
    val resolvedPainter = rememberLiveNowPlayingCoverPainter(context, heroRequest, preview, liveCoverHolder)
    val hasCachedOriginal = remember(context, heroRequest) {
        heroRequest != null && runCatching {
            SingletonImageLoader.get(context).memoryCache?.get(MemoryCache.Key(heroRequest.stableCacheKey)) != null
        }.getOrDefault(false)
    }
    val originalUpgradeRequest = remember(context, heroRequest, hasCachedOriginal) {
        if (heroRequest != null && !hasCachedOriginal) {
            heroRequest.toCoilImageRequest(context = context, crossfadeMillis = 0)
        } else {
            null
        }
    }
    val thumbFallbackRequest = if (resolvedPainter == null) {
        remember(context, heroRequest) {
            heroRequest?.copy(tier = CoverArtTier.THUMBNAIL_240)?.toCoilImageRequest(context = context, crossfadeMillis = 0)
        }
    } else null

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                val dynamicActive = (animatedHandoffProvider?.invoke() ?: 0f) > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD
                if (!visibleForSheetProvider() || !isMorphingProvider() || dynamicActive) {
                    alpha = 0f
                    clip = false
                } else {
                    val geom = NowPlayingSubViewCoverShadowMath.computeCoverGeometry(
                        coverProgress = coverProgressProvider(),
                        heroRect = heroRect,
                        compactRect = compactRect,
                        stageOriginInRoot = stageOriginInRoot,
                        isPlaying = isPlaying,
                    )
                    alpha = 1f
                    shape = SubViewMorphArtworkShape(
                        rect = geom.rect,
                        cornerRadiusDp = geom.cornerDp,
                    )
                    clip = true
                }
            },
        contentAlignment = Alignment.TopStart,
    ) {
        Box(
            modifier = Modifier
                .size(width = baseWidthDp, height = baseHeightDp)
                .graphicsLayer {
                    val dynamicActive = (animatedHandoffProvider?.invoke() ?: 0f) > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD
                    if (!visibleForSheetProvider() || !isMorphingProvider() || dynamicActive) {
                        alpha = 0f
                    } else {
                        val geom = NowPlayingSubViewCoverShadowMath.computeCoverGeometry(
                            coverProgress = coverProgressProvider(),
                            heroRect = heroRect,
                            compactRect = compactRect,
                            stageOriginInRoot = stageOriginInRoot,
                            isPlaying = isPlaying,
                        )
                        val safeBaseW = size.width.coerceAtLeast(1f)
                        val safeBaseH = size.height.coerceAtLeast(1f)
                        val scale = maxOf(
                            geom.rect.width / safeBaseW,
                            geom.rect.height / safeBaseH,
                        ).coerceIn(0.02f, 4f)
                        transformOrigin = TransformOrigin.Center
                        translationX = geom.rect.center.x - safeBaseW * 0.5f
                        translationY = geom.rect.center.y - safeBaseH * 0.5f
                        scaleX = scale
                        scaleY = scale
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
                    modifier = Modifier.size(minOf(baseWidthDp, baseHeightDp) * 0.44f),
                )
                if (thumbFallbackRequest != null) {
                    AsyncImage(
                        model = thumbFallbackRequest,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        onSuccess = { state ->
                            liveCoverHolder?.publish(heroRequest?.artworkIdentityKey, state.painter, NowPlayingLiveCoverPainterHolder.PRIORITY_THUMBNAIL)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            if (originalUpgradeRequest != null) {
                AsyncImage(
                    model = originalUpgradeRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onSuccess = { state ->
                        liveCoverHolder?.publish(heroRequest?.artworkIdentityKey, state.painter, NowPlayingLiveCoverPainterHolder.PRIORITY_HERO)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // G2 hairline border matching AmNowPlayingArtwork's MochiRoundedRectangle outline and
        // breathScale-matched stroke width inside the clipped cover layer.
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {}
                .drawBehind {
                    val dynamicActive = (animatedHandoffProvider?.invoke() ?: 0f) > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD
                    if (!visibleForSheetProvider() || !isMorphingProvider() || dynamicActive) return@drawBehind
                    val geom = NowPlayingSubViewCoverShadowMath.computeCoverGeometry(
                        coverProgress = coverProgressProvider(),
                        heroRect = heroRect,
                        compactRect = compactRect,
                        stageOriginInRoot = stageOriginInRoot,
                        isPlaying = isPlaying,
                    )
                    val w = geom.rect.width.coerceAtLeast(1f)
                    val h = geom.rect.height.coerceAtLeast(1f)
                    val qW = ((w * 2f).roundToInt().coerceAtLeast(1)) * 0.5f
                    val qH = ((h * 2f).roundToInt().coerceAtLeast(1)) * 0.5f
                    val outline = MochiRoundedRectangle(geom.cornerDp.dp).createOutline(
                        size = Size(w, h),
                        layoutDirection = layoutDirection,
                        density = this,
                    )
                    translate(left = geom.rect.left, top = geom.rect.top) {
                        scale(scaleX = w / qW, scaleY = h / qH, pivot = Offset.Zero) {
                            drawOutline(
                                outline = outline,
                                color = Color.White.copy(alpha = geom.borderAlpha),
                                style = Stroke(width = geom.borderWidthDp.dp.toPx()),
                            )
                        }
                    }
                },
        )
    }
}
