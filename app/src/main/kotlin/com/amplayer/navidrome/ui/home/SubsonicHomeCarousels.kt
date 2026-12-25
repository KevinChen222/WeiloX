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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.HomeCarouselCardSpec
import com.amplayer.navidrome.ui.HomeSectionSpec
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.common.podcast
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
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
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onAlbumLongPress: (Album, Float, Rect, Rect, (Rect) -> Boolean) -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onPlaylistLongPress: (Playlist, String, String, Float, Rect, Rect) -> Unit,
    onOpenPodcast: (Podcast) -> Unit = {},
    onPodcastLongPress: (Podcast, String, String, Float, Rect, Rect, (Podcast) -> Unit, (Rect) -> Boolean) -> Unit = { _, _, _, _, _, _, _, _ -> },
    onPlaySong: (Song) -> Unit = {},
    onSongLongPress: (Song, Float, Rect) -> Unit = { _, _, _ -> },
    onOpenArtist: (Artist) -> Unit = {},
    onOpenGenre: (String) -> Unit = {},
    onPlayArtistRadio: (Artist) -> Unit = {},
) {
    val colors = AmTheme.colors
    val typography = AmTheme.typography
    val density = LocalDensity.current
    val sectionTitleStyle = remember(typography, colors.labelPrimary) {
        typography.title2.copy(color = colors.labelPrimary)
    }
    val sectionSubtitleStyle = remember(typography, colors.labelSecondary) {
        typography.subhead.copy(color = colors.labelSecondary)
    }
    val cardTitleStyle = remember(typography, colors.labelPrimary) {
        HomeCarouselCardSpec.resolveTitleTextStyle(typography.subhead, colors.labelPrimary)
    }
    val cardArtistStyle = remember(typography, colors.labelSecondary) {
        HomeCarouselCardSpec.resolveArtistTextStyle(typography.caption1, colors.labelSecondary)
    }
    val cardMetrics = remember(density, cardTitleStyle.lineHeight, cardArtistStyle.lineHeight) {
        HomeCarouselCardSpec.computeMetrics(
            coverSize = HomeCarouselCardSpec.AlbumCoverSize,
            titleLineHeight = cardTitleStyle.lineHeight,
            artistLineHeight = cardArtistStyle.lineHeight,
            density = density,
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
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(
            modifier = Modifier.padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            BasicText(
                text = section.title,
                style = sectionTitleStyle,
            )
            val sectionSub = section.subtitle?.trim().orEmpty()
            if (sectionSub.isNotEmpty()) {
                BasicText(
                    text = sectionSub,
                    style = sectionSubtitleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val rowOverscroll = rememberMochiOverscrollEffect()
        LazyRow(
            state = rowState,
            overscrollEffect = rowOverscroll,
            modifier = Modifier
                .height(cardMetrics.rowHeight)
                .mochiContainedScroll(rowOverscroll),
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(
                items = section.items,
                key = { item ->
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
                contentType = { item ->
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
            ) { item ->
                when (item) {
                    is HomeShelfItem.Album -> {
                        val album = item.album
                        val sourceKey = remember(section.testTagPrefix, album.id) {
                            "${section.testTagPrefix}${album.id}"
                        }
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        val onTapCard = remember(album, sourceKey, boundsRef, onOpenAlbumWithAnchor, onOpenAlbum) {
                            {
                                val anchor = boundsRef.toAnchor(
                                    sourceKey = sourceKey,
                                    cornerRadiusDp = AmArtworkRadii.GridCardDp,
                                )
                                if (onOpenAlbumWithAnchor != null && anchor != null) {
                                    onOpenAlbumWithAnchor(album, anchor)
                                } else {
                                    onOpenAlbum(album)
                                }
                            }
                        }
                        val onOpenCardMenu = remember(
                            album,
                            sourceKey,
                            onAlbumLongPress,
                            boundsRef,
                            onOpenAlbumWithAnchor,
                            onOpenAlbum,
                        ) {
                            { anchorY: Float, anchorBounds: Rect ->
                                val artworkBounds = boundsRef.currentUnclippedBoundsInRoot()
                                    ?: Rect(
                                        anchorBounds.left,
                                        anchorBounds.top,
                                        anchorBounds.right,
                                        anchorBounds.top + anchorBounds.width,
                                    )
                                onAlbumLongPress(album, anchorY, anchorBounds, artworkBounds) { liveArtworkBounds ->
                                    val anchor = boundsRef.toAnchor(
                                        sourceKey = sourceKey,
                                        cornerRadiusDp = AmArtworkRadii.GridCardDp,
                                    )?.withFloatingPreviewOpening(
                                        liveArtworkBoundsInRoot = liveArtworkBounds,
                                        cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                                    )
                                    if (onOpenAlbumWithAnchor != null && anchor != null) {
                                        onOpenAlbumWithAnchor(album, anchor)
                                        true
                                    } else {
                                        onOpenAlbum(album)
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
                                    onClick = onTapCard,
                                )
                                .testTag(sourceKey)
                                .amContextMenuAnchorTrigger(
                                    onTap = onTapCard,
                                    mergeDescendants = true,
                                    onOpenMenu = onOpenCardMenu,
                                ),
                            verticalArrangement = Arrangement.spacedBy(cardMetrics.verticalSpacing),
                        ) {
                            val zoomController = LocalAlbumZoomController.current
                            val albumCoverRequest = remember(album.serverId, album.coverArtId) {
                                SubsonicCoverRequest.from(album, CoverArtTier.GRID_400)
                            }
                            AmCoverArtwork(
                                request = albumCoverRequest,
                                contentDescription = null,
                                shape = HomeArtworkCardShape,
                                onPainterLoaded = { painter ->
                                    zoomController?.registerSourceCoverPainter(sourceKey, painter)
                                },
                                modifier = Modifier
                                    .size(cardMetrics.coverSize)
                                    .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                                    .weiloCardPressFeedback(shape = HomeArtworkCardShape),
                                placeholderContent = cardPlaceholder,
                            )
                            HomeCarouselSingleLineText(
                                text = item.title,
                                style = cardTitleStyle,
                                slotHeight = cardMetrics.titleSlotHeight,
                            )
                            HomeCarouselSingleLineText(
                                text = item.subtitle,
                                style = cardArtistStyle,
                                slotHeight = cardMetrics.artistSlotHeight,
                            )
                        }
                    }

                    is HomeShelfItem.Playlist -> Box(
                        modifier = Modifier.automationTarget("home.section.item", AutomationTargetType.ALBUM_CARD, label = item.title, dataId = item.playlist.id, entryId = "${section.testTagPrefix}playlist_${item.playlist.id}", onClick = { onOpenPlaylist(item.playlist) }),
                    ) {
                        HomeShelfPlaylistCard(
                            item = item,
                            section = section,
                            cardMetrics = cardMetrics,
                            cardTitleStyle = cardTitleStyle,
                            cardArtistStyle = cardArtistStyle,
                            cardPlaceholder = cardPlaceholder,
                            onOpenPlaylist = onOpenPlaylist,
                            onPlaylistLongPress = onPlaylistLongPress,
                        )
                    }

                    is HomeShelfItem.Podcast -> Box(
                        modifier = Modifier.automationTarget("home.section.item", AutomationTargetType.ALBUM_CARD, label = item.title, dataId = item.podcast.id, entryId = "${section.testTagPrefix}podcast_${item.podcast.id}", onClick = { onOpenPodcast(item.podcast) }),
                    ) {
                        HomeShelfPodcastCard(
                            item = item,
                            section = section,
                            cardMetrics = cardMetrics,
                            cardTitleStyle = cardTitleStyle,
                            cardArtistStyle = cardArtistStyle,
                            podcastCardPlaceholder = podcastCardPlaceholder,
                            onOpenPodcast = onOpenPodcast,
                            onPodcastLongPress = onPodcastLongPress,
                        )
                    }

                    is HomeShelfItem.SongItem -> Box(
                        modifier = Modifier.automationTarget("home.section.item", AutomationTargetType.BUTTON, label = item.title, dataId = item.song.id, entryId = "${section.testTagPrefix}song_${item.song.id}", onClick = { onPlaySong(item.song) }),
                    ) {
                        HomeShelfSongCard(
                            item = item,
                            section = section,
                            cardMetrics = cardMetrics,
                            cardTitleStyle = cardTitleStyle,
                            cardArtistStyle = cardArtistStyle,
                            cardPlaceholder = cardPlaceholder,
                            onPlaySong = onPlaySong,
                            onSongLongPress = onSongLongPress,
                        )
                    }

                    is HomeShelfItem.ArtistItem -> Box(
                        modifier = Modifier.automationTarget("home.section.item", AutomationTargetType.ALBUM_CARD, label = item.title, dataId = item.artist.id, entryId = "${section.testTagPrefix}artist_${item.artist.id}", onClick = { onOpenArtist(item.artist) }),
                    ) {
                        HomeShelfArtistCard(
                            item = item,
                            section = section,
                            cardMetrics = cardMetrics,
                            cardTitleStyle = cardTitleStyle,
                            cardArtistStyle = cardArtistStyle,
                            onOpenArtist = onOpenArtist,
                        )
                    }

                    is HomeShelfItem.GenreItem -> HomeShelfGenreCard(
                        item = item,
                        section = section,
                        cardMetrics = cardMetrics,
                        cardTitleStyle = cardTitleStyle,
                        cardArtistStyle = cardArtistStyle,
                        onOpenGenre = onOpenGenre,
                    )

                    is HomeShelfItem.ArtistRadioItem -> HomeShelfArtistRadioCard(
                        item = item,
                        section = section,
                        cardMetrics = cardMetrics,
                        cardTitleStyle = cardTitleStyle,
                        cardArtistStyle = cardArtistStyle,
                        onPlayArtistRadio = onPlayArtistRadio,
                    )
                }
            }
        }
    }
}
