package com.amplayer.navidrome.ui.artist

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.physics.liquidButtonGesture
import com.amplayer.navidrome.core.liquidglass.physics.rememberLiquidButtonState
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.ARTIST_DETAIL_MORE_ANCHOR_ID
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_CUSTOM_PHOTO
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_FAVORITE
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_PLAY
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_RESET_PHOTO
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_SHUFFLE
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.DetailCornerActionCapsule
import com.amplayer.navidrome.ui.DetailCornerBackButton
import com.amplayer.navidrome.ui.DetailCornerGlassSpec
import com.amplayer.navidrome.ui.DetailCornerTopBar
import com.amplayer.navidrome.ui.buildArtistMoreMenuActions
import com.amplayer.navidrome.ui.common.CustomArtworkController
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.resolveArtistAlbumSortOrderFromMenuAction
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.mochiBounce
import ui.feice.mochi.effect.mask.MochiSmoothGradient

internal val ARTIST_CONTENT_HORIZONTAL_PADDING = 20.dp
internal val ARTIST_HERO_PLAY_BUTTON_SIZE = 40.dp
internal val ARTIST_ALBUM_GRID_COLUMN_GAP = 12.dp
internal val ARTIST_ALBUM_GRID_ROW_GAP = 20.dp
internal const val ARTIST_HERO_ASPECT_RATIO = 0.92f
internal const val ARTIST_BACKDROP_CROSSFADE_MS = 340

@Stable
internal class ArtistHeroBottomBlendCache {
    private var cachedColor: Color = Color.Unspecified
    private var cachedFadeEndY: Float = Float.NaN
    private var cachedBrush: Brush? = null

    fun obtain(color: Color, fadeEndY: Float): Brush {
        val existing = cachedBrush
        if (existing != null && cachedColor == color && cachedFadeEndY == fadeEndY) {
            return existing
        }
        val created = MochiSmoothGradient.vertical(
            from = color.copy(alpha = 0f),
            to = color,
            startY = 0f,
            endY = fadeEndY,
        )
        cachedColor = color
        cachedFadeEndY = fadeEndY
        cachedBrush = created
        return created
    }
}

@Composable
internal fun ArtistHeroSection(
    artist: Artist?,
    sortedAlbums: List<Album>,
    pluginSongs: ImmutableList<Song>,
    customArtistImageRequest: ImageRequest?,
    customArtistHeroFailed: Boolean,
    onCustomArtistHeroError: () -> Unit,
    heroImageRequest: ImageRequest?,
    syncBackingPainter: Painter? = null,
    animatedBackdropColorState: State<Color>,
    topScrimBrush: Brush,
    bottomBlendCache: ArtistHeroBottomBlendCache,
    heroTitleShadow: Shadow,
    primaryInk: Color,
    disabledInk: Color,
    secondaryCircleFill: Color,
    playButtonIconTint: Color,
    favoriteActiveTint: Color,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onShuffleArtist: ((Artist, List<Album>, List<Song>) -> Unit)?,
    onPlayArtistSongs: ((List<Song>, Int) -> Unit)?,
    onToggleFavoriteArtist: ((Artist) -> Unit)?,
) {
    val isStarred = artist?.isStarred == true
    val artistIdentityKey = artist?.let { "${it.serverId.value}:${it.id}" }
    val retainedPainterRef = remember(artistIdentityKey) { arrayOfNulls<Painter>(1) }
    val activeRequest = if (customArtistImageRequest != null && !customArtistHeroFailed) {
        customArtistImageRequest
    } else {
        heroImageRequest
    }
    var loadedForActiveRequest by remember(artistIdentityKey, activeRequest) { mutableStateOf(false) }
    if (syncBackingPainter != null) {
        retainedPainterRef[0] = syncBackingPainter
    }
    val backingPainter = syncBackingPainter ?: retainedPainterRef[0]

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(ARTIST_HERO_ASPECT_RATIO),
    ) {
        // Full-bleed immersive artist photo blending seamlessly into extracted page color
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    drawRect(
                        color = lerp(
                            animatedBackdropColorState.value,
                            Color.Black,
                            0.22f,
                        ),
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            if (backingPainter == null && !loadedForActiveRequest) {
                Text(
                    text = artist?.name?.take(1)?.uppercase() ?: "♪",
                    style = AmTheme.typography.body.copy(
                        fontSize = 84.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = Color.White.copy(alpha = 0.22f),
                )
            }
            if (backingPainter != null && !loadedForActiveRequest) {
                Image(
                    painter = backingPainter,
                    contentDescription = if (activeRequest == null) artist?.name else null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (customArtistImageRequest != null && !customArtistHeroFailed) {
                AsyncImage(
                    model = customArtistImageRequest,
                    contentDescription = artist?.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    onSuccess = { state ->
                        retainedPainterRef[0] = state.painter
                        loadedForActiveRequest = true
                    },
                    onError = { onCustomArtistHeroError() },
                )
            } else if (heroImageRequest != null) {
                AsyncImage(
                    model = heroImageRequest,
                    contentDescription = artist?.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    onSuccess = { state ->
                        retainedPainterRef[0] = state.painter
                        loadedForActiveRequest = true
                    },
                )
            }
        }

        // Subtle top scrim for status bar & white top-bar controls legibility over bright photos
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(116.dp)
                .background(topScrimBrush),
        )

        // Seamless multi-stop bottom gradient blending artwork into full-bleed backdrop
        // with a solid bottom lock strip so fractional DPI never creates a 1px seam.
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(256.dp)
                .drawBehind {
                    val targetColor = animatedBackdropColorState.value
                    val fadeEndY = (size.height * 0.94f).coerceAtLeast(1f)
                    val brush = bottomBlendCache.obtain(
                        color = targetColor,
                        fadeEndY = fadeEndY,
                    )
                    drawRect(
                        brush = brush,
                        topLeft = Offset.Zero,
                        size = Size(size.width, fadeEndY),
                    )
                    drawRect(
                        color = targetColor,
                        topLeft = Offset(0f, fadeEndY - 1f),
                        size = Size(
                            size.width,
                            (size.height - fadeEndY + 1f).coerceAtLeast(0f),
                        ),
                    )
                },
        )

        // Centered ExtraBold artist title + circular [ Shuffle | Play | Favorite ] triad
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(
                    start = ARTIST_CONTENT_HORIZONTAL_PADDING,
                    end = ARTIST_CONTENT_HORIZONTAL_PADDING,
                    bottom = 14.dp,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val hasPlayableContent = sortedAlbums.isNotEmpty() ||
                (pluginSongs.isNotEmpty() && onPlayArtistSongs != null)

            Text(
                text = artist?.name ?: stringResource(R.string.bm_artist),
                style = AmTheme.typography.largeTitle.copy(
                    fontSize = 34.sp,
                    lineHeight = 38.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.5).sp,
                    textAlign = TextAlign.Center,
                    shadow = heroTitleShadow,
                ),
                color = primaryInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                minFontScale = 0.85f,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                // Shuffle translucent glass circle button
                LiquidGlassCircleButton(
                    onClick = {
                        if (artist != null && onShuffleArtist != null) {
                            onShuffleArtist(artist, sortedAlbums, pluginSongs)
                        } else {
                            val firstAlbum = sortedAlbums.firstOrNull()
                            if (firstAlbum != null) {
                                onPlayAlbumQuick(firstAlbum, AlbumQuickPlayMode.SHUFFLE)
                            } else if (pluginSongs.isNotEmpty()) {
                                onPlayArtistSongs?.invoke(pluginSongs.shuffled(), 0)
                            }
                        }
                    },
                    contentDescription = stringResource(R.string.bm_shuffle),
                    size = 44.dp,
                    enabled = hasPlayableContent,
                    style = LiquidGlassStyle.ON_ARTWORK,
                    tintColor = secondaryCircleFill,
                    backdrop = null,
                ) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.Shuffle),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(
                            if (hasPlayableContent) primaryInk else disabledInk,
                        ),
                        modifier = Modifier.size(18.dp),
                    )
                }

                // Primary 56dp solid white Play CTA with tinted knockout triangle
                LiquidGlassCircleButton(
                    onClick = {
                        val firstAlbum = sortedAlbums.firstOrNull()
                        if (firstAlbum != null) {
                            onPlayAlbumQuick(firstAlbum, AlbumQuickPlayMode.PLAY_NOW)
                        } else if (pluginSongs.isNotEmpty()) {
                            onPlayArtistSongs?.invoke(pluginSongs, 0)
                        }
                    },
                    contentDescription = stringResource(R.string.bm_play),
                    modifier = Modifier.testTag("artist_hero_play"),
                    size = 56.dp,
                    enabled = hasPlayableContent,
                    style = LiquidGlassStyle.CLEAR,
                    tintColor = Color.White,
                    faceDarkFractionProvider = { 0f },
                    backdrop = null,
                ) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.Play),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(playButtonIconTint),
                        modifier = Modifier
                            .size(22.dp)
                            .offset(x = 1.5.dp),
                    )
                }

                // Favorite star translucent glass circle button
                LiquidGlassCircleButton(
                    onClick = {
                        artist?.let { onToggleFavoriteArtist?.invoke(it) }
                    },
                    contentDescription = stringResource(
                        if (isStarred) R.string.bm_unfavorite else R.string.bm_artist_favorite,
                    ),
                    size = 44.dp,
                    enabled = artist != null && onToggleFavoriteArtist != null,
                    style = LiquidGlassStyle.ON_ARTWORK,
                    tintColor = secondaryCircleFill,
                    backdrop = null,
                ) {
                    Image(
                        painter = rememberVectorPainter(
                            WeiloMochiIcons.star(selected = isStarred),
                        ),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(
                            if (isStarred) favoriteActiveTint else primaryInk,
                        ),
                        modifier = Modifier
                            .size(19.dp)
                            .mochiBounce(trigger = isStarred),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ArtistDetailTopChrome(
    artist: Artist?,
    sortedAlbums: List<Album>,
    pluginSongs: ImmutableList<Song>,
    selectedSortOrder: ArtistAlbumSortOrder,
    updateSortOrder: (ArtistAlbumSortOrder) -> Unit,
    statusBarTopDp: Dp,
    artistBackdropColor: Color,
    artistArtworkPalette: ArtworkPalette,
    topFeatherAlphaState: State<Float>,
    pinnedTitleAlphaState: State<Float>,
    artistTopChromeKey: AlbumZoomTopChromeKey,
    cornerGlassSpec: DetailCornerGlassSpec,
    activeGlassBackdrop: LiquidBackdrop,
    appMenuBackdrop: LiquidBackdrop?,
    glassTier: LiquidGlassTier,
    isNavTransitioning: Boolean,
    isOverHero: Boolean,
    primaryInk: Color,
    favoriteActiveTint: Color,
    customArtworkController: CustomArtworkController?,
    customArtistImagePath: String?,
    customArtistPhotoLabel: String,
    resetArtistPhotoLabel: String,
    launchArtistPhotoPicker: () -> Unit,
    contextMenu: AmContextMenuState?,
    onBack: () -> Unit,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onShuffleArtist: ((Artist, List<Album>, List<Song>) -> Unit)?,
    onToggleFavoriteArtist: ((Artist) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val topBarIconColor = primaryInk

    Box(
        modifier = modifier
            .fillMaxWidth()
            .albumZoomSourceTopChrome(artistTopChromeKey),
    ) {
        // Edge-free progressive scrim in the extracted artist color when scrolled past hero
        AmTopProgressiveScrim(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(AmTopChromeMetrics.progressiveScrimHeight(statusBarTopDp)),
            baseColor = artistBackdropColor,
            alphaProvider = { topFeatherAlphaState.value },
            backdrop = activeGlassBackdrop,
            enableProgressiveBlur = !isNavTransitioning || !isOverHero,
        )

        // Layer C: Floating adaptive Liquid Glass top controls (44dp `<` circle + 104x44dp `[ star | ... ]` pill)
        DetailCornerTopBar(
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            DetailCornerBackButton(
                onClick = onBack,
                spec = cornerGlassSpec,
                iconTint = topBarIconColor,
                backdrop = activeGlassBackdrop,
                glassTier = glassTier,
                canSampleBackdrop = { true },
                testTag = "artist_detail_back",
                modifier = Modifier.align(Alignment.CenterStart),
            )

            Text(
                text = artist?.name ?: "",
                style = AmTheme.typography.navInlineTitle.copy(
                    textAlign = TextAlign.Center,
                ),
                color = primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                minFontScale = 0.85f,
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(0.44f)
                    .graphicsLayer { alpha = pinnedTitleAlphaState.value },
            )

            // Right merged Liquid Glass pill: `[ star | ... ]`
            val isStarred = artist?.isStarred == true
            val starIcon = WeiloMochiIcons.star(selected = isStarred)
            val customPhotoIcon = WeiloMochiIcons.image(selected = false)
            val resetPhotoIcon = WeiloMochiIcons.refresh()
            val checkmarkIcon = WeiloMochiIcons.checkmark()

            val openArtistMoreMenu: (Rect) -> Unit = { bounds ->
                val rootHeight = view.height.coerceAtLeast(1).toFloat()
                val anchorY = (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                val menuActions = buildArtistMoreMenuActions(
                    hasAlbums = sortedAlbums.isNotEmpty(),
                    canToggleFavorite = artist != null && onToggleFavoriteArtist != null,
                    isStarred = isStarred,
                    selectedSortOrder = selectedSortOrder,
                    activeTint = favoriteActiveTint,
                    canCustomizePhoto = artist != null && customArtworkController != null,
                    hasCustomPhoto = customArtistImagePath != null,
                    customPhotoLabel = customArtistPhotoLabel,
                    resetPhotoLabel = resetArtistPhotoLabel,
                    starIcon = starIcon,
                    customPhotoIcon = customPhotoIcon,
                    resetPhotoIcon = resetPhotoIcon,
                    selectedSortIcon = checkmarkIcon,
                )
                contextMenu?.show(
                    header = null,
                    actions = menuActions,
                    anchorYFraction = anchorY,
                    anchorBoundsInRoot = bounds,
                    anchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                    isDarkSurface = true,
                    ambientPalette = artistArtworkPalette,
                    backdrop = appMenuBackdrop,
                    onAction = { action ->
                        when (action.id) {
                            ARTIST_MENU_ACTION_PLAY ->
                                sortedAlbums.firstOrNull()?.let { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NOW) }
                            ARTIST_MENU_ACTION_SHUFFLE -> {
                                if (artist != null && onShuffleArtist != null) {
                                    onShuffleArtist(artist, sortedAlbums, pluginSongs)
                                } else {
                                    sortedAlbums.firstOrNull()?.let { onPlayAlbumQuick(it, AlbumQuickPlayMode.SHUFFLE) }
                                }
                            }
                            ARTIST_MENU_ACTION_FAVORITE ->
                                artist?.let { onToggleFavoriteArtist?.invoke(it) }
                            ARTIST_MENU_ACTION_CUSTOM_PHOTO ->
                                launchArtistPhotoPicker()
                            ARTIST_MENU_ACTION_RESET_PHOTO ->
                                artist?.let { customArtworkController?.resetArtistImage(it.serverId, it.id) }
                            else -> resolveArtistAlbumSortOrderFromMenuAction(action.id)
                                ?.let(updateSortOrder)
                        }
                    },
                )
            }

            DetailCornerActionCapsule(
                spec = cornerGlassSpec,
                backdrop = activeGlassBackdrop,
                glassTier = glassTier,
                canSampleBackdrop = { true },
                primaryActionContentDescription = stringResource(
                    if (isStarred) R.string.bm_artist_unfavorite else R.string.bm_artist_favorite,
                ),
                primaryActionTestTag = "artist_detail_favorite",
                primaryActionEnabled = artist != null && onToggleFavoriteArtist != null,
                onPrimaryActionClick = { artist?.let { onToggleFavoriteArtist?.invoke(it) } },
                moreAnchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                moreTestTag = "artist_detail_more",
                moreIconTint = topBarIconColor,
                onOpenMoreMenu = openArtistMoreMenu,
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                Image(
                    painter = rememberVectorPainter(starIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(
                        if (isStarred) favoriteActiveTint else topBarIconColor,
                    ),
                    modifier = Modifier
                        .offset(x = (-1).dp)
                        .size(22.dp)
                        .mochiBounce(trigger = isStarred),
                )
            }
        }
    }
}

@Composable
internal fun ArtistHeroPlayButton(
    enabled: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val buttonState = rememberLiquidButtonState()
    val pressScale by animateFloatAsState(
        targetValue = if (buttonState.isPressed) 0.91f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 560f),
        label = "artist_hero_play_scale",
    )

    Box(
        modifier = modifier
            .size(ARTIST_HERO_PLAY_BUTTON_SIZE)
            .testTag("artist_hero_play_button")
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
                alpha = if (enabled) 1f else 0.45f
            }
            .clip(CircleShape)
            .background(accentColor, CircleShape)
            .liquidButtonGesture(
                state = buttonState,
                enabled = enabled,
                allowVerticalScrollYield = true,
                role = Role.Button,
                contentDescription = stringResource(R.string.bm_play),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = rememberVectorPainter(AmIcons.Play),
            contentDescription = null,
            colorFilter = ColorFilter.tint(Color.White),
            modifier = Modifier
                .size(16.dp)
                .offset(x = 1.5.dp),
        )
    }
}
