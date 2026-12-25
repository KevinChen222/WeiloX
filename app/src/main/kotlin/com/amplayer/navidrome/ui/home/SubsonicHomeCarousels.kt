package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreviewStyle
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidmenu.computeAnticipationLiftedBounds
import com.amplayer.navidrome.core.liquidmenu.liquidMenuPressAnticipation
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.ui.HomeCarouselCardSpec
import com.amplayer.navidrome.ui.HomeSectionSpec
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.common.podcast
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.withFloatingPreviewOpening
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.overscroll.mochiContainedScroll
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect

@Composable
internal fun HomeOfflineModeBanner(
    hoistedChevronForward: ImageVector,
    onOpenDownloads: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val bannerInteractionSource = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .testTag("home_offline_banner")
            .clip(AmHardwareShapes.Capsule)
            .background(colors.brandContainer, AmHardwareShapes.Capsule)
            .weiloTrackRowPressFeedback(
                shape = AmHardwareShapes.Capsule,
                interactionSource = bannerInteractionSource,
                tint = colors.brandPrimary,
                enabled = onOpenDownloads != null,
            )
            .clickable(
                interactionSource = bannerInteractionSource,
                indication = null,
                enabled = onOpenDownloads != null,
            ) { onOpenDownloads?.invoke() }
            .padding(horizontal = 18.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.bm_home_offline_banner),
            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
            color = colors.brandPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.bm_manage),
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Bold),
                color = colors.brandPrimary,
            )
            Image(
                painter = rememberVectorPainter(hoistedChevronForward),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.brandPrimary),
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

@Composable
internal fun HomeCarouselSingleLineText(
    text: String,
    style: TextStyle,
    slotHeight: Dp,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(slotHeight),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicText(
            text = text,
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight(
                    align = Alignment.CenterVertically,
                    unbounded = true,
                ),
        )
    }
}

@Composable
internal fun HomeShelfHorizontalCarousel(
    section: HomeSectionSpec,
    rowState: LazyListState,
    activeServerId: ServerId,
    metrics: HomeResponsiveMetrics,
    renderStyle: HomeSectionRenderStyle,
    actions: ListenNowActions,
    menuHandlers: ListenNowContextMenuHandlers,
) {
    val colors = AmTheme.colors
    val typography = AmTheme.typography
    val density = LocalDensity.current
    val cardTitleStyle = remember(typography, colors.labelPrimary, metrics.cardTitleSize, metrics.cardTitleLineHeight) {
        HomeCarouselCardSpec.resolveTitleTextStyle(
            baseStyle = typography.subhead.copy(
                fontSize = metrics.cardTitleSize,
                lineHeight = metrics.cardTitleLineHeight,
            ),
            color = colors.labelPrimary,
        )
    }
    val cardArtistStyle = remember(typography, colors.labelSecondary, metrics.cardSubtitleSize, metrics.cardSubtitleLineHeight) {
        HomeCarouselCardSpec.resolveArtistTextStyle(
            baseStyle = typography.caption1.copy(
                fontSize = metrics.cardSubtitleSize,
                lineHeight = metrics.cardSubtitleLineHeight,
                fontWeight = FontWeight.Normal,
            ),
            color = colors.labelSecondary,
        )
    }
    val cardMetrics = remember(density, metrics.squareSize, cardTitleStyle.lineHeight, cardArtistStyle.lineHeight, metrics.coverToTitleGap, metrics.titleToSubtitleGap) {
        HomeCarouselCardSpec.computeMetrics(
            coverSize = metrics.squareSize,
            titleLineHeight = cardTitleStyle.lineHeight,
            artistLineHeight = cardArtistStyle.lineHeight,
            density = density,
            verticalSpacing = metrics.coverToTitleGap,
            titleToArtistSpacing = metrics.titleToSubtitleGap,
        )
    }
    val placeholderIcon = WeiloMochiIcons.musicalNotes(selected = false)
    val podcastPlaceholderIcon = WeiloMochiIcons.podcast(selected = false)
    val cardPlaceholder: @Composable () -> Unit = remember(placeholderIcon, colors.labelTertiary) {
        {
            Image(
                painter = rememberVectorPainter(placeholderIcon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.labelTertiary),
                modifier = Modifier
                    .size(28.dp)
                    .clearAndSetSemantics {},
            )
        }
    }
    val podcastCardPlaceholder: @Composable () -> Unit = remember(podcastPlaceholderIcon, colors.labelTertiary) {
        {
            Image(
                painter = rememberVectorPainter(podcastPlaceholderIcon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.labelTertiary),
                modifier = Modifier
                    .size(28.dp)
                    .clearAndSetSemantics {},
            )
        }
    }
    val attribution = section.attribution
    val showAttributedHeader = attribution != null &&
        canOpenHomeSectionAttribution(attribution) &&
        actions.onOpenSectionAttribution != null
    val onSeeAll: (() -> Unit)? = remember(section, actions.canOpenSectionSeeAll, actions.onOpenSectionSeeAll) {
        val handler = actions.onOpenSectionSeeAll
        if (handler != null && actions.canOpenSectionSeeAll(section)) {
            { handler(section) }
        } else {
            null
        }
    }
    RegisterAutomationScrollContainer("home.section.${section.id}", listState = rowState)

    Column {
        if (showAttributedHeader && attribution != null) {
            HomeAttributedSectionHeader(
                sectionId = section.id,
                serverId = activeServerId,
                attribution = attribution,
                metrics = metrics,
                onClick = { actions.onOpenSectionAttribution?.invoke(attribution) },
            )
            Spacer(modifier = Modifier.height(metrics.attributedHeaderToCoverGap))
        } else {
            HomeStandardSectionHeader(
                sectionId = section.id,
                title = section.title,
                subtitle = section.subtitle,
                metrics = metrics,
                onSeeAll = onSeeAll,
            )
            Spacer(modifier = Modifier.height(metrics.sectionHeaderToCoverGap))
        }

        if (renderStyle == HomeSectionRenderStyle.PORTRAIT_EDITORIAL) {
            HomePortraitEditorialCarousel(
                section = section,
                rowState = rowState,
                metrics = metrics,
                onOpenPlaylist = actions.onOpenPlaylist,
                onOpenItem = { item ->
                    when (item) {
                        is HomeShelfItem.Album -> actions.onOpenAlbum(item.album)
                        is HomeShelfItem.Playlist -> actions.onOpenPlaylist(item.playlist)
                        is HomeShelfItem.Podcast -> actions.onOpenPodcast(item.podcast)
                        is HomeShelfItem.SongItem -> {
                            if (item.song.isPodcastEpisode) actions.onPlayPodcastEpisode(item.song) else actions.onPlaySong(item.song)
                        }
                        is HomeShelfItem.ArtistItem -> actions.onOpenArtist(item.artist)
                        is HomeShelfItem.GenreItem -> actions.onOpenGenre(item.genre.name)
                        is HomeShelfItem.ArtistRadioItem -> actions.onPlayArtistRadio(item.artist)
                    }
                },
                onPlaylistEditorialLongPress = { playlist, sourceKey, subtitle, anchorY, resting, lifted, scale ->
                    menuHandlers.openPlaylistMenu(
                        playlist,
                        sourceKey,
                        subtitle,
                        HomePreviewTriggerBounds(anchorY, resting, resting, lifted, scale),
                        CoverArtTier.DETAIL_640,
                        metrics.portraitCornerRadiusDp,
                        AmContextMenuAlbumPreviewStyle.FULL_BLEED_HERO,
                        null,
                    )
                },
            )
            return
        }

        val rowOverscroll = rememberMochiOverscrollEffect()
        LazyRow(
            state = rowState,
            overscrollEffect = rowOverscroll,
            modifier = Modifier
                .height(cardMetrics.rowHeight)
                .mochiContainedScroll(rowOverscroll),
            contentPadding = PaddingValues(horizontal = metrics.horizontalMargin),
            horizontalArrangement = Arrangement.spacedBy(metrics.cardGap),
        ) {
            itemsIndexed(
                items = section.items,
                key = { _, item ->
                    when (item) {
                        is HomeShelfItem.Album -> "${section.testTagPrefix}${item.album.id}"
                        is HomeShelfItem.Playlist -> "${section.testTagPrefix}playlist_${item.playlist.id}"
                        is HomeShelfItem.Podcast -> "${section.testTagPrefix}podcast_${item.podcast.id}"
                        is HomeShelfItem.SongItem -> "${section.testTagPrefix}song_${item.song.id}"
                        is HomeShelfItem.ArtistItem -> "${section.testTagPrefix}artist_${item.artist.id}"
                        is HomeShelfItem.GenreItem -> "${section.testTagPrefix}genre_${item.genre.name}"
                        is HomeShelfItem.ArtistRadioItem -> "${section.testTagPrefix}radio_${item.artist.id}"
                    }
                },
                contentType = { _, item ->
                    when (item) {
                        is HomeShelfItem.Album -> "album_card"
                        is HomeShelfItem.Playlist -> "playlist_card"
                        is HomeShelfItem.Podcast -> "podcast_card"
                        is HomeShelfItem.SongItem -> "song_card"
                        is HomeShelfItem.ArtistItem -> "artist_card"
                        is HomeShelfItem.GenreItem -> "genre_card"
                        is HomeShelfItem.ArtistRadioItem -> "artist_radio_card"
                    }
                },
            ) { index, item ->
                val occurrence = index + 1
                when (item) {
                    is HomeShelfItem.Album -> {
                        val album = item.album
                        val sourceKey = remember(section.testTagPrefix, album.id) { "${section.testTagPrefix}${album.id}" }
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        val anticipationState = rememberLiquidMenuPressAnticipationState()
                        val cardShape = metrics.squareCardShape
                        val onTapCard = remember(album, sourceKey, boundsRef, actions.onOpenAlbumWithAnchor, actions.onOpenAlbum, metrics.squareCornerRadiusDp) {
                            {
                                val anchor = boundsRef.toAnchor(sourceKey = sourceKey, cornerRadiusDp = metrics.squareCornerRadiusDp)
                                val openWithAnchor = actions.onOpenAlbumWithAnchor
                                if (openWithAnchor != null && anchor != null) openWithAnchor(album, anchor) else actions.onOpenAlbum(album)
                            }
                        }
                        val onOpenCardMenu = remember(
                            album, sourceKey, menuHandlers.openCarouselAlbumMenu, boundsRef,
                            actions.onOpenAlbumWithAnchor, actions.onOpenAlbum, anticipationState, metrics.squareCornerRadiusDp,
                        ) {
                            { anchorY: Float, anchorBounds: Rect ->
                                val artworkBounds = boundsRef.currentUnclippedBoundsInRoot()
                                    ?: Rect(anchorBounds.left, anchorBounds.top, anchorBounds.right, anchorBounds.top + anchorBounds.width)
                                val liftedScale = anticipationState.currentScale
                                menuHandlers.openCarouselAlbumMenu(
                                    album,
                                    sourceKey,
                                    HomePreviewTriggerBounds(
                                        anchorY = anchorY,
                                        restingAnchorBounds = anchorBounds,
                                        restingArtworkBounds = artworkBounds,
                                        liftedArtworkBounds = computeAnticipationLiftedBounds(artworkBounds, liftedScale),
                                        liftedScale = liftedScale,
                                    ),
                                ) { liveArtworkBounds ->
                                    val anchor = boundsRef.toAnchor(sourceKey = sourceKey, cornerRadiusDp = metrics.squareCornerRadiusDp)
                                        ?.withFloatingPreviewOpening(liveArtworkBounds, AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP)
                                    val openWithAnchor = actions.onOpenAlbumWithAnchor
                                    if (openWithAnchor != null && anchor != null) {
                                        openWithAnchor(album, anchor)
                                        true
                                    } else {
                                        actions.onOpenAlbum(album)
                                        false
                                    }
                                }
                            }
                        }
                        Column(
                            modifier = Modifier
                                .width(cardMetrics.coverSize)
                                .height(cardMetrics.rowHeight)
                                .automationTarget(
                                    id = "home.section.item",
                                    type = AutomationTargetType.ALBUM_CARD,
                                    label = item.title,
                                    dataId = album.id,
                                    entryId = sourceKey,
                                    occurrence = occurrence,
                                    onClick = onTapCard,
                                    onLongClick = { onOpenCardMenu(0.5f, boundsRef.currentUnclippedBoundsInRoot() ?: Rect.Zero) },
                                )
                                .testTag(sourceKey)
                                .amContextMenuAnchorTrigger(
                                    onTap = onTapCard,
                                    anchorId = sourceKey,
                                    mergeDescendants = true,
                                    anticipationState = anticipationState,
                                    onOpenMenu = onOpenCardMenu,
                                ),
                        ) {
                            val zoomController = LocalAlbumZoomController.current
                            val albumCoverRequest = remember(album.serverId, album.coverArtId) {
                                SubsonicCoverRequest.from(album, CoverArtTier.GRID_400)
                            }
                            Box(
                                modifier = Modifier
                                    .size(cardMetrics.coverSize)
                                    .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                                    .liquidMenuPressAnticipation(anticipationState, cardShape, colors.isDark),
                            ) {
                                AmCoverArtwork(
                                    request = albumCoverRequest,
                                    contentDescription = null,
                                    shape = cardShape,
                                    onPainterLoaded = { painter -> zoomController?.registerSourceCoverPainter(sourceKey, painter) },
                                    modifier = Modifier.fillMaxSize(),
                                    placeholderContent = cardPlaceholder,
                                )
                            }
                            Spacer(modifier = Modifier.height(cardMetrics.verticalSpacing))
                            HomeCardTitleWithExplicitBadge(item.title, cardTitleStyle, cardMetrics.titleSlotHeight, item.isExplicit)
                            Spacer(modifier = Modifier.height(cardMetrics.titleToArtistSpacing))
                            HomeCarouselSingleLineText(item.subtitle, cardArtistStyle, cardMetrics.artistSlotHeight)
                        }
                    }

                    is HomeShelfItem.Playlist -> HomeShelfPlaylistCard(
                        item, section, cardMetrics, cardTitleStyle, cardArtistStyle, cardPlaceholder,
                        actions.onOpenPlaylist, menuHandlers.openCarouselPlaylistMenu, metrics, occurrence,
                    )
                    is HomeShelfItem.Podcast -> HomeShelfPodcastCard(
                        item, section, cardMetrics, cardTitleStyle, cardArtistStyle, podcastCardPlaceholder,
                        actions.onOpenPodcast, menuHandlers.openCarouselPodcastMenu, metrics, occurrence,
                    )
                    is HomeShelfItem.SongItem -> HomeShelfSongCard(
                        item, section, cardMetrics, cardTitleStyle, cardArtistStyle, cardPlaceholder,
                        { song -> if (song.isPodcastEpisode) actions.onPlayPodcastEpisode(song) else actions.onPlaySong(song) },
                        menuHandlers.openSongMenu, metrics, occurrence,
                    )
                    is HomeShelfItem.ArtistItem -> HomeShelfArtistCard(
                        item, section, cardMetrics, cardTitleStyle, cardArtistStyle, actions.onOpenArtist, occurrence,
                    )
                    is HomeShelfItem.GenreItem -> HomeShelfGenreCard(
                        item, section, cardMetrics, cardTitleStyle, cardArtistStyle, actions.onOpenGenre, occurrence,
                    )
                    is HomeShelfItem.ArtistRadioItem -> HomeShelfArtistRadioCard(
                        item, section, cardMetrics, cardTitleStyle, cardArtistStyle, actions.onPlayArtistRadio, occurrence,
                    )
                }
            }
        }
    }
}
