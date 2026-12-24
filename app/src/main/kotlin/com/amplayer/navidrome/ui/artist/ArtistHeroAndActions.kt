package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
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
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import java.io.File
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.elastic.mochiPressDeform

internal val ARTIST_CONTENT_HORIZONTAL_PADDING = 20.dp
internal val ARTIST_ALBUM_GRID_COLUMN_GAP = 12.dp
internal val ARTIST_ALBUM_GRID_ROW_GAP = 20.dp
internal const val ARTIST_BACKDROP_CROSSFADE_MS = 280

/** Plump rounded Play triangle calibrated to Apple Music's hero Play CTA proportions (26:30 visual ratio). */
internal val ArtistHeroPlayIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "ArtistHeroPlay",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(5.4f, 4.45f)
            arcTo(1.75f, 1.75f, 0f, false, true, 8.08f, 2.96f)
            lineTo(19.65f, 10.51f)
            arcTo(1.75f, 1.75f, 0f, false, true, 19.65f, 13.49f)
            lineTo(8.08f, 21.04f)
            arcTo(1.75f, 1.75f, 0f, false, true, 5.4f, 19.55f)
            close()
        }
    }.build()
}

@Composable
internal fun ArtistHeroSection(
    state: ArtistHeroUiState,
    metrics: ArtistLayoutMetrics,
    scrollDistanceProvider: () -> Float,
    actions: ArtistHeroActions,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val heroHeightPx = with(LocalDensity.current) { metrics.heroHeight.toPx() }
    var customImageFailed by remember(state.customArtistImagePath) { mutableStateOf(false) }
    val effectiveCustomPath = state.customArtistImagePath?.takeIf {
        it.isNotBlank() && !customImageFailed
    }
    val selectedHeroImage = remember(state.heroImages) {
        selectBestArtistHeroImage(state.heroImages, targetAspectRatio = 1f)
    }
    val heroAlignment = remember(selectedHeroImage?.focalPoint) {
        resolveHeroImageAlignment(selectedHeroImage?.focalPoint)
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
            // Preserve lower-tier memory cache key as placeholder to prevent cold-open flash (#30).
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
    // Never read scrollDistanceProvider() in composition: defer opacity to graphicsLayer and gate
    // play interactivity via derivedStateOf so scrolling stays zero-recomposition at 120Hz.
    val playEnabled by remember(state.canPlay, scrollDistanceProvider, heroHeightPx) {
        derivedStateOf {
            state.canPlay &&
                computeArtistHeroForegroundAlpha(scrollDistanceProvider(), heroHeightPx) >= ARTIST_HERO_CLICKABLE_ALPHA_THRESHOLD
        }
    }
    val playDescription = stringResource(R.string.bm_play)
    val accentColor = AmTheme.colors.brandPrimary
    val placeholderColor = AmTheme.colors.labelTertiary
    val initial = state.artist?.name?.trim()?.take(1)?.uppercase().orEmpty().ifEmpty { "♪" }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(metrics.heroHeight)
            .clipToBounds()
            .background(AmTheme.colors.surfaceElevated),
    ) {
        Text(
            text = initial,
            style = AmTheme.typography.body.copy(
                fontSize = 84.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = placeholderColor,
            modifier = Modifier.align(Alignment.Center),
        )

        if (heroImageRequest != null) {
            AsyncImage(
                model = heroImageRequest,
                contentDescription = state.artist?.name,
                contentScale = ContentScale.Crop,
                alignment = heroAlignment,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = computeArtistHeroImageParallaxCompensationPx(
                            scrollDistancePx = scrollDistanceProvider(),
                            heroHeightPx = heroHeightPx,
                        )
                    },
                onSuccess = { success ->
                    actions.onHeroBitmapLoaded(success.result.image.toBitmap())
                },
                onError = {
                    actions.onHeroBitmapLoaded(null)
                    if (effectiveCustomPath != null) customImageFailed = true
                },
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.34f)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.56f),
                        ),
                    ),
                ),
        )

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(
                    start = metrics.horizontalPadding,
                    end = metrics.horizontalPadding,
                    bottom = 18.dp,
                )
                .graphicsLayer {
                    alpha = computeArtistHeroForegroundAlpha(
                        scrollDistancePx = scrollDistanceProvider(),
                        heroHeightPx = heroHeightPx,
                    )
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = state.artist?.name ?: stringResource(R.string.bm_artist),
                style = AmTheme.typography.largeTitle.copy(
                    fontSize = 34.sp,
                    lineHeight = 38.sp,
                    fontWeight = FontWeight.ExtraBold,
                ),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(metrics.playButtonSize)
                    .testTag("artist_hero_play")
                    .automationTarget(
                        id = "library.artist.detail.play",
                        type = AutomationTargetType.BUTTON,
                        label = playDescription,
                        enabled = playEnabled,
                        onClick = actions.onPrimaryPlay,
                    )
                    .then(if (playEnabled) Modifier.mochiPressDeform(scale = 0.94f) else Modifier)
                    .clip(CircleShape)
                    .background(accentColor, CircleShape)
                    .clickable(
                        enabled = playEnabled,
                        role = Role.Button,
                        onClick = actions.onPrimaryPlay,
                    )
                    .semantics { contentDescription = playDescription },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(ArtistHeroPlayIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(Color.White),
                    modifier = Modifier
                        .size(22.dp)
                        .offset(x = 1.5.dp),
                )
            }
        }
    }
}
