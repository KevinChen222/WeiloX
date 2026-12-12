package com.amplayer.navidrome.ui.album

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmGaussianShadowPainter
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButtonGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AlbumBackdropPalette
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.liquidglass.components.liquidInteractiveGlass
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuTriggerBloomState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.AlbumCacheConfirmOutcome
import com.amplayer.navidrome.ui.AlbumMetadataFormatter
import com.amplayer.navidrome.ui.DetailCornerChromeMetrics
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.albumCoverSwipeDismiss
import com.amplayer.navidrome.ui.player.NowPlayingIcons
import com.amplayer.navidrome.ui.resolveAlbumCacheConfirmOutcome
import com.amplayer.navidrome.ui.showNotice
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.Text as MochiText

internal const val ALBUM_HERO_COVER_WIDTH_FRACTION: Float = 0.677f
internal val ALBUM_CONTENT_HORIZONTAL_PADDING = 20.dp
internal val ALBUM_HERO_TOP_OFFSET =
    DetailCornerChromeMetrics.TopOffset + DetailCornerChromeMetrics.ControlHeight + 24.dp
internal val ALBUM_ACTION_BUTTON_HEIGHT = 48.dp
internal val ALBUM_PLAY_BUTTON_WIDTH = 160.dp

private const val ALBUM_DETAIL_CACHE_ANCHOR_ID: String = "album_detail_cache_confirm"
private const val ALBUM_CACHE_ACTION_YES: String = "album_cache_yes"
private const val ALBUM_CACHE_ACTION_NO: String = "album_cache_no"

@Composable
internal fun AlbumHeroSection(
    album: Album,
    songs: List<Song>,
    heroCoverSize: Dp,
    heroPainter: Painter?,
    heroShadowPainter: AmGaussianShadowPainter,
    albumBackdrop: AlbumBackdropPalette,
    ambientPalette: ArtworkPalette,
    isLightBackdrop: Boolean,
    primaryInk: Color,
    artistInk: Color,
    metaInk: Color,
    descriptionInk: Color,
    secondaryInk: Color,
    actionCircleFill: Color,
    actionCircleBorder: Color,
    albumQualityBadge: AudioQualityBadge?,
    normalizedDescription: String?,
    downloadedSongIds: ImmutableSet<String>,
    isZoomTransitioning: Boolean,
    zoomController: AlbumZoomController?,
    isListSettledAtTop: () -> Boolean,
    viewportWidthPx: () -> Float,
    viewportHeightPx: () -> Float,
    albumRootCoordsProvider: () -> LayoutCoordinates?,
    hideHeroArtworkProvider: (() -> Boolean)?,
    hideHeroShadowProvider: (() -> Boolean)?,
    heroShadowStrengthProvider: () -> Float,
    onHeroArtworkLocalBoundsChanged: ((Rect) -> Unit)?,
    onOpenArtworkViewer: () -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onPlayAlbum: (Album, List<Song>, startIndex: Int, shuffle: Boolean) -> Unit,
    onDownloadAlbum: ((Album, List<Song>) -> Unit)?,
    contextMenu: AmContextMenuState?,
    appMenuBackdrop: LiquidBackdrop?,
    toastController: WeiloToastController,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val view = LocalView.current

    DisposableEffect(
        zoomController,
        zoomController?.openSessionId,
        album.serverId,
        album.id,
    ) {
        zoomController?.setHeroArtworkComposed(true)
        onDispose {
            zoomController?.setHeroArtworkComposed(false)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(
                start = ALBUM_CONTENT_HORIZONTAL_PADDING,
                end = ALBUM_CONTENT_HORIZONTAL_PADDING,
                top = ALBUM_HERO_TOP_OFFSET,
                bottom = if (normalizedDescription != null) 20.dp else 22.dp,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Centered G2 cover, seeded from the decoded transition or memory-cache painter.
        // Supports 2D cover-area swipe/fling-to-dismiss when opened via Album Zoom.
        val heroBorderColor = if (isLightBackdrop) {
            Color.Black.copy(alpha = 0.05f)
        } else {
            Color.White.copy(alpha = 0.10f)
        }
        val heroShadowBaseAlpha = if (isLightBackdrop) 0.34f else 0.42f
        val latestIsZoomTransitioning by rememberUpdatedState(isZoomTransitioning)
        val latestHeroCoverArtId by rememberUpdatedState(album.coverArtId)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .albumCoverSwipeDismiss(
                    controller = zoomController,
                    isAtListTop = isListSettledAtTop,
                    viewportWidthPx = viewportWidthPx,
                    viewportHeightPx = viewportHeightPx,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(heroCoverSize)
                    .testTag("album_detail_hero_artwork")
                    .pointerInput(album.serverId, album.id, album.coverArtId) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (!latestIsZoomTransitioning && !latestHeroCoverArtId.isNullOrBlank()) {
                                    onOpenArtworkViewer()
                                }
                            },
                        )
                    }
                    .onGloballyPositioned { heroCoords ->
                        val root = albumRootCoordsProvider()
                        if (
                            onHeroArtworkLocalBoundsChanged != null &&
                            root != null &&
                            root.isAttached &&
                            heroCoords.isAttached
                        ) {
                            val localRect = root.localBoundingBoxOf(
                                sourceCoordinates = heroCoords,
                                clipBounds = false,
                            )
                            if (!localRect.isEmpty) {
                                onHeroArtworkLocalBoundsChanged(localRect)
                            }
                        }
                    }
                    .graphicsLayer {
                        alpha = if (hideHeroArtworkProvider?.invoke() == true) 0f else 1f
                    }
                    .drawBehind {
                        if (
                            hideHeroArtworkProvider?.invoke() == true ||
                            hideHeroShadowProvider?.invoke() == true
                        ) {
                            return@drawBehind
                        }
                        val strength = heroShadowStrengthProvider().let {
                            if (it.isFinite()) it.coerceIn(0f, 1f) else 1f
                        }
                        if (strength <= 0.002f) return@drawBehind
                        heroShadowPainter.draw(
                            drawScope = this,
                            rect = Rect(0f, 0f, size.width, size.height),
                            cornerRadiusPx = AmArtworkRadii.DetailHeroDp.dp.toPx(),
                            blurRadiusPx = 22.dp.toPx() * strength,
                            offsetYPx = 10.dp.toPx() * strength,
                            alpha = heroShadowBaseAlpha * strength,
                        )
                    }
                    .clip(AmHardwareShapes.DetailHero)
                    .then(
                        if (heroPainter == null) {
                            Modifier.background(colors.artworkPlaceholder, AmHardwareShapes.DetailHero)
                        } else {
                            Modifier
                        },
                    )
                    .drawWithCache {
                        val outline = AmHardwareShapes.DetailHero.createOutline(size, layoutDirection, this)
                        val stroke = Stroke(width = 0.5.dp.toPx())
                        onDrawWithContent {
                            drawContent()
                            val strength = heroShadowStrengthProvider().let {
                                if (it.isFinite()) it.coerceIn(0f, 1f) else 1f
                            }
                            val borderAlpha = heroBorderColor.alpha * strength
                            if (borderAlpha > 0.001f) {
                                drawOutline(
                                    outline = outline,
                                    color = heroBorderColor.copy(alpha = borderAlpha),
                                    style = stroke,
                                )
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (heroPainter == null) {
                    Image(
                        painter = rememberVectorPainter(WeiloMochiIcons.musicalNotes(selected = false)),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(secondaryInk),
                        modifier = Modifier.size(52.dp),
                    )
                } else {
                    Image(
                        painter = heroPainter,
                        contentDescription = album.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(22.dp))

        MochiText(
            text = album.title,
            style = AmTheme.typography.title2.copy(
                fontSize = 23.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
                textAlign = TextAlign.Center,
            ),
            color = primaryInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            minFontScale = 0.85f,
        )

        Spacer(modifier = Modifier.height(3.dp))

        val artistInteractionSource = remember { MutableInteractionSource() }
        Text(
            text = album.displayArtist,
            style = AmTheme.typography.title3.copy(
                fontSize = 20.sp,
                lineHeight = 25.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = (-0.2).sp,
                textAlign = TextAlign.Center,
            ),
            color = artistInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .testTag("album_detail_artist")
                .clip(AmHardwareShapes.SearchField)
                .weiloTrackRowPressFeedback(
                    shape = AmHardwareShapes.SearchField,
                    interactionSource = artistInteractionSource,
                    tint = artistInk,
                    enabled = album.effectiveArtists.isNotEmpty(),
                )
                .clickable(
                    interactionSource = artistInteractionSource,
                    indication = null,
                    enabled = album.effectiveArtists.isNotEmpty(),
                ) {
                    onGoToArtists(album.serverId, album.effectiveArtists)
                }
                .padding(horizontal = 10.dp, vertical = 2.dp),
        )

        val fallbackSongGenres = remember(songs) {
            songs.flatMap { it.genres }
        }
        val genreLabel = remember(album.genres, fallbackSongGenres) {
            AlbumMetadataFormatter.formatDisplayGenres(
                albumGenres = album.genres,
                fallbackSongGenres = fallbackSongGenres,
            )
        }
        val yearLabel = album.year?.takeIf { it > 0 }?.let {
            stringResource(R.string.bm_year_label, it)
        }
        val isDolbyAtmosQuality = albumQualityBadge is AudioQualityBadge.DolbyAtmos
        val isLosslessQuality = albumQualityBadge?.isLossless == true
        val qualityLabel = AlbumMetadataFormatter.resolveQualityLabel(context, albumQualityBadge)
        if (genreLabel != null || yearLabel != null || qualityLabel != null) {
            Spacer(modifier = Modifier.height(5.dp))
            val metaStyle = AmTheme.typography.caption1.copy(
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("album_detail_metadata"),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (genreLabel != null) {
                    Text(
                        text = genreLabel,
                        style = metaStyle,
                        color = metaInk,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (yearLabel != null || qualityLabel != null) {
                        Text(
                            text = AlbumMetadataFormatter.METADATA_DOT_SEPARATOR,
                            style = metaStyle,
                            color = metaInk,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                if (yearLabel != null) {
                    Text(
                        text = if (qualityLabel != null) {
                            "$yearLabel${AlbumMetadataFormatter.METADATA_DOT_SEPARATOR}"
                        } else {
                            yearLabel
                        },
                        style = metaStyle,
                        color = metaInk,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                if (qualityLabel != null) {
                    when {
                        isDolbyAtmosQuality -> {
                            // Borderless Apple Music-style Dolby Atmos vector wordmark (`DD Dolby Atmos`).
                            Image(
                                painter = rememberVectorPainter(NowPlayingIcons.DolbyAtmosWordmark),
                                contentDescription = qualityLabel,
                                colorFilter = ColorFilter.tint(metaInk),
                                modifier = Modifier
                                    .size(width = 92.dp, height = 13.dp)
                                    .offset(y = 1.dp),
                            )
                        }
                        isLosslessQuality -> {
                            Image(
                                painter = rememberVectorPainter(NowPlayingIcons.Lossless),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(metaInk),
                                modifier = Modifier.size(width = 19.dp, height = 10.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = qualityLabel,
                                style = metaStyle,
                                color = metaInk,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        else -> {
                            Text(
                                text = qualityLabel,
                                style = metaStyle,
                                color = metaInk,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Action Bar: centered [48dp shuffle] [160x48dp Play] (MochiButtonGroup) + [48dp +/check]
        val playEnabled = songs.isNotEmpty()
        val actionHighlightColor = if (isLightBackdrop) Color.Black else Color.White
        val baseTonal = weiloMochiButtonColors(style = MochiButtonStyle.Tonal)
        val shuffleColors = remember(
            baseTonal,
            actionCircleFill,
            actionCircleBorder,
            primaryInk,
            actionHighlightColor,
        ) {
            baseTonal.copy(
                container = actionCircleFill,
                content = primaryInk,
                outline = actionCircleBorder,
                glow = actionHighlightColor.copy(alpha = 0.20f),
                disabledContainer = actionCircleFill.copy(
                    alpha = (actionCircleFill.alpha * 0.7f).coerceAtLeast(0.04f),
                ),
                disabledContent = primaryInk.copy(alpha = 0.45f),
            )
        }
        val playColors = remember(
            baseTonal,
            isLightBackdrop,
            primaryInk,
            albumBackdrop.backgroundColor,
        ) {
            if (isLightBackdrop) {
                baseTonal.copy(
                    container = Color.Black.copy(alpha = 0.10f),
                    content = primaryInk,
                    outline = Color.Black.copy(alpha = 0.08f),
                    glow = Color.Black.copy(alpha = 0.16f),
                    disabledContainer = Color.Black.copy(alpha = 0.06f),
                    disabledContent = primaryInk.copy(alpha = 0.45f),
                )
            } else {
                baseTonal.copy(
                    container = Color.White,
                    content = albumBackdrop.backgroundColor,
                    outline = Color.Transparent,
                    glow = Color.White.copy(alpha = 0.28f),
                    disabledContainer = Color.White.copy(alpha = 0.65f),
                    disabledContent = albumBackdrop.backgroundColor.copy(alpha = 0.72f),
                )
            }
        }
        val playInk = if (isLightBackdrop) {
            primaryInk.copy(alpha = if (playEnabled) 1f else 0.45f)
        } else {
            albumBackdrop.backgroundColor.copy(alpha = if (playEnabled) 1f else 0.72f)
        }
        val playLabel = stringResource(R.string.bm_play)
        val shuffleLabel = stringResource(R.string.bm_shuffle)
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeiloMochiButtonGroup(spacing = 14.dp) {
                WeiloMochiIconButton(
                    onClick = { onPlayAlbum(album, songs, 0, true) },
                    contentDescription = shuffleLabel,
                    enabled = playEnabled,
                    size = ALBUM_ACTION_BUTTON_HEIGHT,
                    style = MochiButtonStyle.Tonal,
                    yieldToScroll = true,
                    colors = shuffleColors,
                    modifier = Modifier.testTag("album_shuffle_button"),
                ) {
                    Image(
                        painter = rememberVectorPainter(AlbumDetailIcons.Shuffle),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(
                            if (playEnabled) primaryInk else primaryInk.copy(alpha = 0.45f),
                        ),
                        modifier = Modifier.size(24.dp),
                    )
                }

                WeiloMochiButton(
                    onClick = { onPlayAlbum(album, songs, 0, false) },
                    enabled = playEnabled,
                    style = if (isLightBackdrop) MochiButtonStyle.Tonal else MochiButtonStyle.Filled,
                    yieldToScroll = true,
                    minHeight = ALBUM_ACTION_BUTTON_HEIGHT,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    colors = playColors,
                    modifier = Modifier
                        .width(ALBUM_PLAY_BUTTON_WIDTH)
                        .height(ALBUM_ACTION_BUTTON_HEIGHT)
                        .testTag("album_play_button")
                        .semantics { contentDescription = playLabel },
                ) {
                    Image(
                        painter = rememberVectorPainter(AlbumDetailIcons.Play),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(playInk),
                        modifier = Modifier.size(19.dp),
                    )
                    Text(
                        text = playLabel,
                        style = AmTheme.typography.headline.copy(
                            fontSize = 16.5.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = playInk,
                    )
                }
            }

            val allDownloaded = songs.isNotEmpty() && songs.all { it.id in downloadedSongIds }
            if (allDownloaded) {
                val alreadyCachedToast = stringResource(R.string.bm_album_already_cached)
                Box(
                    modifier = Modifier
                        .size(ALBUM_ACTION_BUTTON_HEIGHT)
                        .testTag("album_download_button")
                        .liquidInteractiveGlass(
                            onClick = {
                                toastController.showInfo(alreadyCachedToast)
                            },
                            shape = CircleShape,
                            enabled = playEnabled,
                            allowVerticalScrollYield = true,
                            highlightColor = actionHighlightColor,
                            isLightSurface = isLightBackdrop,
                            contentDescription = stringResource(R.string.bm_album_downloaded_a11y),
                        )
                        .clip(CircleShape)
                        .background(actionCircleFill, CircleShape)
                        .drawWithContent {
                            drawContent()
                            drawCircle(
                                color = actionCircleBorder,
                                style = Stroke(width = 0.5.dp.toPx()),
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = rememberVectorPainter(WeiloMochiIcons.checkmark()),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(primaryInk),
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                val cacheTriggerBloom = rememberLiquidMenuTriggerBloomState()
                val openCacheConfirmMenu: (Rect) -> Unit = { bounds ->
                    val rootHeight = view.height.coerceAtLeast(1).toFloat()
                    val anchorY = (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                    contextMenu?.show(
                        header = null,
                        promptTitle = context.getString(R.string.bm_album_download_prompt_title),
                        actions = persistentListOf(),
                        quickActions = persistentListOf(
                            AmContextMenuAction(
                                id = ALBUM_CACHE_ACTION_YES,
                                label = context.getString(R.string.bm_yes),
                                isActive = true,
                                activeTint = colors.brandPrimary,
                                testTag = "album_cache_confirm_yes",
                            ),
                            AmContextMenuAction(
                                id = ALBUM_CACHE_ACTION_NO,
                                label = context.getString(R.string.bm_no),
                                testTag = "album_cache_confirm_no",
                            ),
                        ),
                        anchorYFraction = anchorY,
                        anchorBoundsInRoot = bounds,
                        anchorId = ALBUM_DETAIL_CACHE_ANCHOR_ID,
                        isDarkSurface = !isLightBackdrop,
                        ambientPalette = ambientPalette,
                        backdrop = appMenuBackdrop,
                        preferredWidthDp = 196f,
                        cornerRadiusDp = 28f,
                        anchorGapDp = 8f,
                        hideTriggerSource = false,
                        panelTestTag = "album_cache_confirm_menu",
                        onAction = { selected ->
                            if (selected.id == ALBUM_CACHE_ACTION_YES) {
                                val outcome = resolveAlbumCacheConfirmOutcome(
                                    isLocalFolder = album.serverId.isLocalFolderId,
                                    allDownloaded = allDownloaded,
                                    hasSongs = songs.isNotEmpty(),
                                    canDownload = onDownloadAlbum != null,
                                )
                                if (outcome == AlbumCacheConfirmOutcome.START_DOWNLOAD) {
                                    onDownloadAlbum?.invoke(album, songs)
                                }
                                outcome.showNotice(toastController, context)
                            }
                        },
                    )
                }
                val downloadAlbumDesc = stringResource(R.string.bm_album_download_a11y)
                Box(
                    modifier = Modifier
                        .size(ALBUM_ACTION_BUTTON_HEIGHT)
                        .testTag("album_download_button")
                        .semantics {
                            role = Role.Button
                            contentDescription = downloadAlbumDesc
                        }
                        .liquidMenuTrigger(
                            enabled = playEnabled,
                            isInScrollableContainer = true,
                            bloomShape = CircleShape,
                            bloomLiftScale = 1.10f,
                            anchorId = ALBUM_DETAIL_CACHE_ANCHOR_ID,
                            bloomState = cacheTriggerBloom,
                            onOpen = openCacheConfirmMenu,
                        )
                        .clip(CircleShape)
                        .background(actionCircleFill, CircleShape)
                        .drawWithContent {
                            drawContent()
                            drawCircle(
                                color = actionCircleBorder,
                                style = Stroke(width = 0.5.dp.toPx()),
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = rememberVectorPainter(WeiloMochiIcons.add()),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(
                            if (playEnabled) primaryInk else primaryInk.copy(alpha = 0.45f),
                        ),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }

        if (normalizedDescription != null) {
            Spacer(modifier = Modifier.height(18.dp))
            AlbumDescriptionBlock(
                description = normalizedDescription,
                textColor = descriptionInk,
                actionColor = primaryInk,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Pixel-calibrated Album Detail vector icons matching the reference geometry, stroke weights,
 * solid shuffle arrowheads, and optical proportions.
 */
@Immutable
internal object AlbumDetailIcons {
    private const val VIEWPORT = 24f

    /** Bold crossing S-curves with solid rounded triangular arrowheads matching the reference shuffle glyph. */
    val Shuffle: ImageVector by lazy {
        iconBuilder("AlbumShuffle").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.45f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Continuous S-curve (bottom-left -> top-right)
                moveTo(2.8f, 16.7f)
                horizontalLineTo(5.6f)
                curveTo(10.0f, 16.7f, 11.2f, 7.3f, 15.6f, 7.3f)
                horizontalLineTo(17.4f)
                // Split crossing S-curve (top-left -> bottom-right)
                moveTo(2.8f, 7.3f)
                horizontalLineTo(5.6f)
                curveTo(7.1f, 7.3f, 8.2f, 8.2f, 9.2f, 9.6f)
                moveTo(12.6f, 14.4f)
                curveTo(13.6f, 15.8f, 14.7f, 16.7f, 16.2f, 16.7f)
                horizontalLineTo(17.4f)
            }
            path(fill = SolidColor(Color.Black)) {
                addSolidRightArrowhead(baseX = 16.4f, tipX = 21.6f, cy = 7.3f, halfH = 3.25f)
                addSolidRightArrowhead(baseX = 16.4f, tipX = 21.6f, cy = 16.7f, halfH = 3.25f)
            }
        }.build()
    }

    /** Plump rounded solid Play triangle calibrated to the reference pill button. */
    val Play: ImageVector by lazy {
        iconBuilder("AlbumPlay").apply {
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

    private fun iconBuilder(name: String): ImageVector.Builder = ImageVector.Builder(
        name = name,
        defaultWidth = VIEWPORT.dp,
        defaultHeight = VIEWPORT.dp,
        viewportWidth = VIEWPORT,
        viewportHeight = VIEWPORT,
    )

    private fun PathBuilder.addSolidRightArrowhead(
        baseX: Float,
        tipX: Float,
        cy: Float,
        halfH: Float,
    ) {
        val r = 0.65f
        moveTo(baseX, cy - halfH + r)
        arcTo(r, r, 0f, false, true, baseX + r * 1.45f, cy - halfH + r * 0.25f)
        lineTo(tipX - r * 0.9f, cy - r * 0.65f)
        arcTo(r, r, 0f, false, true, tipX - r * 0.9f, cy + r * 0.65f)
        lineTo(baseX + r * 1.45f, cy + halfH - r * 0.25f)
        arcTo(r, r, 0f, false, true, baseX, cy + halfH - r)
        close()
    }
}
