package com.amplayer.navidrome.ui.artist.ios27

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.toBitmap
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHit
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.rememberQuantizedBlurEffectPool
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.source.PluginArtistHeroImage
import com.amplayer.navidrome.ui.artist.ArtistHeroPlayIcon
import com.amplayer.navidrome.ui.artist.selectBestArtistHeroImage
import java.io.File
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.mochiBounce
import ui.feice.mochi.effect.elastic.mochiPressDeform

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

@Immutable
internal data class ArtistIos27HeroForegroundState(
    val artistName: String,
    val canPlay: Boolean,
    val hasBioOrProfile: Boolean,
    val isFavorite: Boolean,
    val canToggleFavorite: Boolean,
    val primaryInk: Color,
    val sideButtonFill: Color,
    val playIconTint: Color,
    val isDarkSurface: Boolean,
)

@Immutable
internal data class ArtistIos27HeroForegroundActions(
    val onOpenInfo: () -> Unit,
    val onPlayPrimary: () -> Unit,
    val onToggleFavorite: (() -> Unit)?,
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

    var customImageFailed by remember(state.customArtistImagePath) { mutableStateOf(false) }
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
            coverRequest?.toCoilImageRequest(
                context = context,
                crossfadeMillis = 0,
                placeholderMemoryCacheKey = syncPlaceholderKey,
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
        // Defer scroll parallax, pull-to-zoom, and quantized blur to graphicsLayer so scrolling
        // never triggers composition recomposition at 120Hz.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val scrollPx = scrollOffsetProvider()
                    val overscroll = overscrollStateProvider()
                    val blurProgress = computeIos27HeroBlurProgress(scrollPx, screenWidthPx)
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

        // Subtle top dark gradient behind the status-bar inset keeps white status icons readable over bright hero artwork.
        val statusBarScrimHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding().coerceAtLeast(24.dp) + 40.dp
        Box(
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().height(statusBarScrimHeight).background(
                Brush.verticalGradient(0.00f to Color.Black.copy(alpha = 0.36f), 0.48f to Color.Black.copy(alpha = 0.16f), 1.00f to Color.Transparent),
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
                    val apiFallbackBoost = if (supportsHardwareBlur) 0f else blurProgress * 0.45f
                    val veilAlpha = (scrimProgress * 0.92f + apiFallbackBoost).coerceIn(0f, 1f)
                    if (veilAlpha > 0.001f) {
                        drawRect(color = depthTarget.copy(alpha = veilAlpha))
                    }
                },
        )
    }
}

@Composable
internal fun ArtistIos27HeroForeground(
    state: ArtistIos27HeroForegroundState,
    metrics: ArtistIos27LayoutMetrics,
    actions: ArtistIos27HeroForegroundActions,
    modifier: Modifier = Modifier,
) {
    val infoLabel = stringResource(R.string.artist_action_info)
    val playLabel = stringResource(R.string.bm_play)
    val favoriteLabel = stringResource(
        if (state.isFavorite) R.string.bm_artist_unfavorite else R.string.bm_artist_favorite,
    )
    val infoIcon = WeiloMochiIcons.infoCircle(selected = false)
    val starIcon = WeiloMochiIcons.star(selected = state.isFavorite)
    val favoriteActiveTint = AmTheme.colors.brandPrimary
    val playCircleColor = if (state.isDarkSurface) Color.White else favoriteActiveTint
    val playCircleShadow = if (state.isDarkSurface) {
        Modifier.shadow(
            elevation = 6.dp,
            shape = CircleShape,
            ambientColor = Color.Black.copy(alpha = 0.24f),
            spotColor = Color.Black.copy(alpha = 0.28f),
        )
    } else {
        Modifier.shadow(
            elevation = 6.dp,
            shape = CircleShape,
            ambientColor = favoriteActiveTint.copy(alpha = 0.26f),
            spotColor = favoriteActiveTint.copy(alpha = 0.34f),
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("artist_ios27_hero_foreground"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(metrics.heroTitleTopOffset))

        Text(
            text = state.artistName,
            style = AmTheme.typography.largeTitle.copy(
                fontSize = 30.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
            color = state.primaryInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = metrics.horizontalPadding)
                .testTag("artist_ios27_title"),
        )

        Spacer(modifier = Modifier.height(18.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = metrics.horizontalPadding)
                .testTag("artist_ios27_action_row"),
            horizontalArrangement = Arrangement.spacedBy(
                space = IOS27_ACTION_ROW_SPACING,
                alignment = Alignment.CenterHorizontally,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ios27SideActionCircle(
                size = IOS27_ACTION_SIDE_BUTTON_SIZE,
                fillColor = state.sideButtonFill,
                enabled = state.hasBioOrProfile,
                contentDescription = infoLabel,
                testTag = "artist_ios27_info_btn",
                onClick = actions.onOpenInfo,
                modifier = Modifier.automationTarget(
                    id = "library.artist.detail.info",
                    type = AutomationTargetType.BUTTON,
                    label = infoLabel,
                    enabled = state.hasBioOrProfile,
                    onClick = actions.onOpenInfo,
                ),
            ) {
                Image(
                    painter = rememberVectorPainter(infoIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(state.primaryInk),
                    modifier = Modifier.size(22.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(IOS27_ACTION_PLAY_BUTTON_SIZE)
                    .testTag("artist_hero_play")
                    .automationTarget(
                        id = "library.artist.detail.play",
                        type = AutomationTargetType.BUTTON,
                        label = playLabel,
                        enabled = state.canPlay,
                        onClick = actions.onPlayPrimary,
                    )
                    .then(if (state.canPlay) Modifier.mochiPressDeform(scale = 0.94f) else Modifier)
                    .graphicsLayer { alpha = if (state.canPlay) 1f else 0.45f }
                    .then(playCircleShadow)
                    .clip(CircleShape)
                    .background(playCircleColor, CircleShape)
                    .clickable(
                        enabled = state.canPlay,
                        role = Role.Button,
                        onClick = actions.onPlayPrimary,
                    )
                    .semantics { contentDescription = playLabel },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(ArtistHeroPlayIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(state.playIconTint),
                    modifier = Modifier
                        .size(39.dp)
                        .offset(x = 2.5.dp),
                )
            }

            Ios27SideActionCircle(
                size = IOS27_ACTION_SIDE_BUTTON_SIZE,
                fillColor = state.sideButtonFill,
                enabled = state.canToggleFavorite && actions.onToggleFavorite != null,
                contentDescription = favoriteLabel,
                testTag = "artist_detail_favorite",
                onClick = { actions.onToggleFavorite?.invoke() },
                modifier = Modifier.automationTarget(
                    id = "library.artist.detail.favorite",
                    type = AutomationTargetType.BUTTON,
                    label = favoriteLabel,
                    enabled = state.canToggleFavorite && actions.onToggleFavorite != null,
                    checked = state.isFavorite,
                    onClick = { actions.onToggleFavorite?.invoke() },
                ),
            ) {
                Image(
                    painter = rememberVectorPainter(starIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(
                        if (state.isFavorite) favoriteActiveTint else state.primaryInk,
                    ),
                    modifier = Modifier
                        .size(22.dp)
                        .mochiBounce(trigger = state.isFavorite),
                )
            }
        }
    }
}

@Composable
private fun Ios27SideActionCircle(
    size: androidx.compose.ui.unit.Dp,
    fillColor: Color,
    enabled: Boolean,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(size)
            .testTag(testTag)
            .then(if (enabled) Modifier.mochiPressDeform(scale = 0.94f) else Modifier)
            .graphicsLayer { alpha = if (enabled) 1f else 0.36f }
            .clip(CircleShape)
            .background(fillColor, CircleShape)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        icon()
    }
}
