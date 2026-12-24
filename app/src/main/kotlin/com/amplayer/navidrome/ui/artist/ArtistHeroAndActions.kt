package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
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
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHit
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.ui.ARTIST_DETAIL_MORE_ANCHOR_ID
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_CUSTOM_PHOTO
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_FAVORITE
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_PLAY
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_RESET_PHOTO
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_SHARE
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_SHUFFLE
import com.amplayer.navidrome.ui.DetailCornerActionCapsule
import com.amplayer.navidrome.ui.DetailCornerBackButton
import com.amplayer.navidrome.ui.DetailCornerChromeMetrics
import com.amplayer.navidrome.ui.DetailCornerTopBar
import com.amplayer.navidrome.ui.buildArtistMoreMenuActions
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.resolveArtistAlbumSortOrderFromMenuAction
import java.io.File
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.mochiBounce

internal val ARTIST_CONTENT_HORIZONTAL_PADDING = 20.dp
internal val ARTIST_ALBUM_GRID_COLUMN_GAP = 12.dp
internal val ARTIST_ALBUM_GRID_ROW_GAP = 20.dp
internal const val ARTIST_BACKDROP_CROSSFADE_MS = 280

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
                    painter = rememberVectorPainter(AmIcons.Play),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(Color.White),
                    modifier = Modifier
                        .size(18.dp)
                        .offset(x = 1.5.dp),
                )
            }
        }
    }
}

@Composable
internal fun ArtistDetailTopChrome(
    state: ArtistTopChromeUiState,
    actions: ArtistTopChromeActions,
    modifier: Modifier = Modifier,
) {
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val isDarkMenuSurface = AmTheme.colors.isDark
    val view = LocalView.current
    val statusBarTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val favoriteActiveTint = AmTheme.colors.brandPrimary
    val isStarred = state.isFavorite
    val starIcon = WeiloMochiIcons.star(selected = isStarred)
    val shareIcon = WeiloMochiIcons.share()
    val customPhotoIcon = WeiloMochiIcons.image(selected = false)
    val resetPhotoIcon = WeiloMochiIcons.refresh()
    val checkmarkIcon = WeiloMochiIcons.checkmark()
    val backDescription = stringResource(R.string.bm_back)
    val moreDescription = stringResource(R.string.bm_more)
    val shareLabel = stringResource(R.string.artist_action_share)
    val customPhotoLabel = stringResource(R.string.custom_artist_photo_action)
    val resetPhotoLabel = stringResource(R.string.reset_artist_photo_action)
    val favoriteDescription = stringResource(
        if (isStarred) R.string.bm_artist_unfavorite else R.string.bm_artist_favorite,
    )
    var moreAnchorBounds by remember { mutableStateOf<Rect?>(null) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .albumZoomSourceTopChrome(state.topChromeKey),
    ) {
        AmTopProgressiveScrim(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(AmTopChromeMetrics.progressiveScrimHeight(statusBarTopDp)),
            baseColor = AmTheme.colors.bgCanvas,
            alphaProvider = state.topFeatherAlphaProvider,
            backdrop = state.backdrop,
            enableProgressiveBlur = !state.isNavTransitioning,
            canSampleBackdrop = state.canSampleBackdrop,
        )

        DetailCornerTopBar(
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            DetailCornerBackButton(
                onClick = actions.onBack,
                spec = state.leftGlassSpec,
                iconTint = state.leftGlassSpec.iconTint,
                backdrop = state.backdrop,
                canSampleBackdrop = state.canSampleBackdrop,
                testTag = "artist_detail_back",
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .automationTarget(
                        id = "library.artist.detail.back",
                        type = AutomationTargetType.BUTTON,
                        label = backDescription,
                        onClick = actions.onBack,
                    ),
            )

            val openArtistMoreMenu: (Rect) -> Unit = { bounds ->
                val rootHeight = view.height.coerceAtLeast(1).toFloat()
                val anchorY = (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                val menuActions = buildArtistMoreMenuActions(
                    hasAlbums = state.hasPlayableContent,
                    canToggleFavorite = state.canToggleFavorite,
                    isStarred = isStarred,
                    selectedSortOrder = state.selectedSortOrder,
                    activeTint = favoriteActiveTint,
                    canCustomizePhoto = state.artist != null,
                    hasCustomPhoto = state.hasCustomPhoto,
                    customPhotoLabel = customPhotoLabel,
                    resetPhotoLabel = resetPhotoLabel,
                    starIcon = starIcon,
                    customPhotoIcon = customPhotoIcon,
                    resetPhotoIcon = resetPhotoIcon,
                    selectedSortIcon = checkmarkIcon,
                    canShare = state.canShare && actions.onShareArtist != null,
                    shareLabel = shareLabel,
                    shareIcon = shareIcon,
                )
                contextMenu?.show(
                    header = null,
                    actions = menuActions,
                    anchorYFraction = anchorY,
                    anchorBoundsInRoot = bounds,
                    anchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                    isDarkSurface = isDarkMenuSurface,
                    backdrop = appMenuBackdrop,
                    onAction = { action ->
                        when (action.id) {
                            ARTIST_MENU_ACTION_PLAY -> actions.onPlay()
                            ARTIST_MENU_ACTION_SHUFFLE -> actions.onShuffle()
                            ARTIST_MENU_ACTION_FAVORITE -> actions.onToggleFavorite?.invoke()
                            ARTIST_MENU_ACTION_SHARE -> actions.onShareArtist?.invoke()
                            ARTIST_MENU_ACTION_CUSTOM_PHOTO -> actions.onPickCustomPhoto()
                            ARTIST_MENU_ACTION_RESET_PHOTO -> actions.onResetCustomPhoto()
                            else -> resolveArtistAlbumSortOrderFromMenuAction(action.id)
                                ?.let(actions.onSelectSortOrder)
                        }
                    },
                )
            }

            Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                DetailCornerActionCapsule(
                    spec = state.rightGlassSpec,
                    backdrop = state.backdrop,
                    canSampleBackdrop = state.canSampleBackdrop,
                    primaryActionContentDescription = favoriteDescription,
                    primaryActionTestTag = "artist_detail_favorite",
                    primaryActionEnabled = state.canToggleFavorite,
                    onPrimaryActionClick = { actions.onToggleFavorite?.invoke() },
                    moreAnchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                    moreTestTag = "artist_detail_more",
                    moreIconTint = state.rightGlassSpec.iconTint,
                    onOpenMoreMenu = openArtistMoreMenu,
                ) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .automationTarget(
                                id = "library.artist.detail.favorite",
                                type = AutomationTargetType.BUTTON,
                                label = favoriteDescription,
                                enabled = state.canToggleFavorite,
                                checked = isStarred,
                                onClick = { actions.onToggleFavorite?.invoke() },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = rememberVectorPainter(starIcon),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(
                                if (isStarred) favoriteActiveTint else state.rightGlassSpec.iconTint,
                            ),
                            modifier = Modifier
                                .offset(x = (-1).dp)
                                .size(22.dp)
                                .mochiBounce(trigger = isStarred),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .size(
                            width = DetailCornerChromeMetrics.PillSlotWidth,
                            height = DetailCornerChromeMetrics.ControlHeight,
                        )
                        .onGloballyPositioned { coords ->
                            if (coords.isAttached) moreAnchorBounds = coords.boundsInRoot()
                        }
                        .automationTarget(
                            id = "library.artist.detail.more",
                            type = AutomationTargetType.BUTTON,
                            label = moreDescription,
                            onClick = {
                                val fallbackBounds = Rect(0f, 0f, view.width.toFloat(), 120f)
                                openArtistMoreMenu(moreAnchorBounds ?: fallbackBounds)
                            },
                        ),
                )
            }
        }
    }
}
