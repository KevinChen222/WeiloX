package com.amplayer.navidrome.ui.artist.ios27

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.toBitmap
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHit
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.rememberQuantizedBlurEffectPool
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.source.PluginArtistHeroImage
import com.amplayer.navidrome.ui.artist.selectBestArtistHeroImage
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import java.io.File
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.Text

@Immutable
internal data class ArtistIos27HeroVisualState(
    val artist: Artist?,
    val customArtistImagePath: String?,
    val heroImages: ImmutableList<PluginArtistHeroImage>,
    val fallbackAlbum: Album?,
    val backdropColor: Color,
    val isDarkSurface: Boolean,
    val primaryInk: Color,
    val sideButtonFill: Color,
    val playIconTint: Color,
)

@Composable
internal fun ArtistIos27HeroBackgroundLayer(
    state: ArtistIos27HeroVisualState,
    metrics: ArtistIos27LayoutMetrics,
    scrollOffsetProvider: () -> Float,
    overscrollStateProvider: () -> Ios27OverscrollState,
    onHeroBitmapLoaded: (Bitmap?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val screenWidthPx = with(density) { metrics.screenWidth.toPx().coerceAtLeast(1f) }
    val maxBlurPx = with(density) { IOS27_HERO_MAX_BLUR_DP.toPx() }
    val blurPool = rememberQuantizedBlurEffectPool(maxEntries = 32, stepPx = 2f, clearThreshold = 0.005f)
    val supportsHardwareBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val albumZoomController = LocalAlbumZoomController.current

    var customImageFailed by remember(state.customArtistImagePath) { mutableStateOf(false) }
    var lastLoadedMemoryCacheKey by remember(state.artist?.serverId, state.artist?.id) {
        mutableStateOf<String?>(null)
    }
    val effectiveCustomPath = state.customArtistImagePath?.takeIf { it.isNotBlank() && !customImageFailed }
    val targetAspect = remember(metrics.screenWidth, metrics.heroHeight) {
        (metrics.screenWidth.value / metrics.heroHeight.value.coerceAtLeast(1f)).coerceIn(0.6f, 1.5f)
    }
    val selectedHeroImage = remember(state.heroImages, targetAspect) {
        selectBestArtistHeroImage(state.heroImages, targetAspectRatio = targetAspect)
    }
    val heroAlignment = remember(selectedHeroImage) {
        resolveIos27HeroAlignment(selectedHeroImage)
    }
    val heroImageRequest = remember(
        context,
        effectiveCustomPath,
        selectedHeroImage?.url,
        state.artist?.serverId,
        state.artist?.artistImageUrl,
        state.artist?.coverArtId,
        state.fallbackAlbum?.serverId,
        state.fallbackAlbum?.coverArtId,
    ) {
        if (effectiveCustomPath != null) {
            // Preserve lower-tier memory cache key as placeholder to avoid cold-open flash.
            ImageRequest.Builder(context)
                .data(File(effectiveCustomPath))
                .memoryCacheKey("custom_artwork:HERO:$effectiveCustomPath")
                .placeholderMemoryCacheKey("custom_artwork:${CoverArtTier.THUMBNAIL_240.name}:$effectiveCustomPath")
                .crossfade(0)
                .build()
        } else {
            val artist = state.artist
            val artistCoverId = selectedHeroImage?.url?.takeUnless { it.isBlank() }
                ?: artist?.artistImageUrl?.takeUnless { it.isBlank() }
                ?: artist?.coverArtId?.takeUnless { it.isBlank() }
            val coverRequest = if (artist != null && artistCoverId != null) {
                SubsonicCoverRequest(artist.serverId, artistCoverId, CoverArtTier.DETAIL_640)
            } else {
                state.fallbackAlbum?.let { SubsonicCoverRequest.from(it, CoverArtTier.DETAIL_640) }
            }
            val syncPlaceholderKey = coverRequest?.resolveMemoryCacheHit(context)?.key?.key
            // Keep the previously decoded low-res/fallback hero bitmap visible while a late hi-res
            // hero image fetches so the background never flashes blank mid-transition.
            val placeholderKey = syncPlaceholderKey ?: lastLoadedMemoryCacheKey
            val crossfadeMs = if (syncPlaceholderKey == null && lastLoadedMemoryCacheKey != null) 180 else 0
            coverRequest?.toCoilImageRequest(
                context = context,
                crossfadeMillis = crossfadeMs,
                placeholderMemoryCacheKey = placeholderKey,
            )
        }
    }

    val initialGlyph = state.artist?.name?.trim()?.take(1)?.uppercase().orEmpty().ifEmpty { "♪" }
    val backdropColor = state.backdropColor

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(metrics.heroHeight)
            .clipToBounds()
            .testTag("artist_ios27_hero_background"),
    ) {
        // Outer renderEffect-free cache wrapper: stays Auto (0 extra VRAM, 0 scroll observation)
        // at rest, at scroll=0, and under opaque veil; switches to Offscreen only when half-scrolled
        // with active hardware blur during an un-scrolled AlbumZoom flight so HWUI caches the
        // post-blur VkImage once across the flight instead of re-blurring on every frame.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val isZoomTransitioning = supportsHardwareBlur && albumZoomController?.isTransitioning == true
                    val shouldCachePostBlur = if (isZoomTransitioning) {
                        val scrollPx = scrollOffsetProvider()
                        val blurProgress = computeIos27HeroBlurProgress(scrollPx, screenWidthPx)
                        val scrimProgress = computeIos27HeroScrimProgress(scrollPx, screenWidthPx)
                        val veilAlpha = computeIos27HeroVeilAlpha(
                            scrimProgress = scrimProgress,
                            blurProgress = blurProgress,
                            supportsHardwareBlur = true,
                        )
                        shouldCacheHalfScrolledIos27HeroDuringAlbumZoom(
                            supportsHardwareBlur = true,
                            blurProgress = blurProgress,
                            veilAlpha = veilAlpha,
                            isAlbumZoomTransitioning = true,
                            hasAlbumZoomSourceScrolled = albumZoomController.hasActiveSourceScrolled(),
                            overscrollShiftPx = overscrollStateProvider().foregroundShiftPx,
                        )
                    } else {
                        false
                    }
                    compositingStrategy = if (shouldCachePostBlur) {
                        CompositingStrategy.Offscreen
                    } else {
                        CompositingStrategy.Auto
                    }
                },
        ) {
            // Defer scroll parallax, pull-to-zoom, and quantized blur to graphicsLayer so scrolling
            // never triggers composition recomposition at 120Hz. Once the dissolution veil reaches
            // full opacity, alpha=0f and renderEffect=null let HWUI skip the 24.dp blur entirely.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val scrollPx = scrollOffsetProvider()
                        val blurProgress = computeIos27HeroBlurProgress(scrollPx, screenWidthPx)
                        val scrimProgress = computeIos27HeroScrimProgress(scrollPx, screenWidthPx)
                        val veilAlpha = computeIos27HeroVeilAlpha(
                            scrimProgress = scrimProgress,
                            blurProgress = blurProgress,
                            supportsHardwareBlur = supportsHardwareBlur,
                        )
                        if (shouldSkipIos27HeroBlur(veilAlpha)) {
                            alpha = 0f
                            renderEffect = null
                        } else {
                            val overscroll = overscrollStateProvider()
                            alpha = 1f
                            translationY = if (overscroll.foregroundShiftPx > 0f) {
                                0f
                            } else {
                                computeIos27HeroParallaxTranslationPx(scrollPx)
                            }
                            transformOrigin = TransformOrigin(0.5f, 0f)
                            scaleX = overscroll.heroScale
                            scaleY = overscroll.heroScale
                            renderEffect = blurPool.getOrNull(
                                fraction = blurProgress,
                                maxBlurPx = maxBlurPx,
                            )
                        }
                    },
            ) {
                if (heroImageRequest == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(backdropColor),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = initialGlyph,
                            style = AmTheme.typography.largeTitle.copy(
                                fontSize = 84.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = state.primaryInk.copy(alpha = 0.28f),
                        )
                    }
                } else {
                    AsyncImage(
                        model = heroImageRequest,
                        contentDescription = state.artist?.name,
                        contentScale = ContentScale.Crop,
                        alignment = heroAlignment,
                        modifier = Modifier.fillMaxSize(),
                        onSuccess = { success ->
                            success.result.memoryCacheKey?.key?.let { lastLoadedMemoryCacheKey = it }
                            onHeroBitmapLoaded(success.result.image.toBitmap())
                        },
                        onError = {
                            onHeroBitmapLoaded(null)
                            if (effectiveCustomPath != null) customImageFailed = true
                        },
                    )
                }

                // Multi-stop bottom melt starts near 62% down the hero and reaches 100% backdrop color
                // before the hero boundary so there is never a hard horizontal seam.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.00f to Color.Transparent,
                                0.62f to Color.Transparent,
                                0.74f to backdropColor.copy(alpha = 0.24f),
                                0.84f to backdropColor.copy(alpha = 0.62f),
                                0.93f to backdropColor.copy(alpha = 0.90f),
                                1.00f to backdropColor,
                            ),
                        ),
                )
            }
        }

        // Subtle top dark gradient behind the status-bar inset keeps white status icons readable over bright hero artwork.
        val statusBarScrimHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding().coerceAtLeast(24.dp) + 40.dp
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(statusBarScrimHeight)
                .background(
                    Brush.verticalGradient(
                        0.00f to Color.Black.copy(alpha = 0.36f),
                        0.48f to Color.Black.copy(alpha = 0.16f),
                        1.00f to Color.Transparent,
                    ),
                ),
        )

        // Keep an unscaled bottom-edge safety melt anchored to the outer clip boundary so
        // overscroll pull-to-zoom (scaleY > 1f) never slices the inner gradient into a hard seam.
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(metrics.heroHeight * 0.24f)
                .background(
                    Brush.verticalGradient(
                        0.00f to Color.Transparent,
                        0.55f to backdropColor.copy(alpha = 0.52f),
                        1.00f to backdropColor,
                    ),
                ),
        )

        // Scroll-driven soft dissolution into the extracted backdrop color (plus clean scrim
        // fallback on API < 31 where hardware RenderEffect blur is unavailable).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val scrollPx = scrollOffsetProvider()
                    val blurProgress = computeIos27HeroBlurProgress(scrollPx, screenWidthPx)
                    val scrimProgress = computeIos27HeroScrimProgress(scrollPx, screenWidthPx)
                    val depthProgress = computeIos27BackdropDepthDarkening(scrollPx, screenWidthPx)
                    val depthTarget = if (state.isDarkSurface) {
                        lerp(backdropColor, Color.Black, depthProgress * 0.30f)
                    } else {
                        lerp(backdropColor, Color.Black, depthProgress * 0.03f)
                    }
                    val veilAlpha = computeIos27HeroVeilAlpha(
                        scrimProgress = scrimProgress,
                        blurProgress = blurProgress,
                        supportsHardwareBlur = supportsHardwareBlur,
                    )
                    if (veilAlpha > 0.001f) {
                        val effectiveAlpha = if (shouldSkipIos27HeroBlur(veilAlpha)) 1f else veilAlpha
                        drawRect(color = depthTarget.copy(alpha = effectiveAlpha))
                    }
                },
        )
    }
}
