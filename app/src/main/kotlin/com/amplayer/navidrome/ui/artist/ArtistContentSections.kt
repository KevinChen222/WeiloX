package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.designsystem.theme.toHardwareClipShape
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.withFloatingPreviewOpening
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import com.amplayer.navidrome.ui.showAlbumMenu
import com.amplayer.navidrome.ui.showSongMenu
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text

@Composable
internal fun ArtistLatestReleaseCard(
    latestRelease: Album,
    artistArtworkPalette: ArtworkPalette,
    primaryInk: Color,
    eyebrowInk: Color,
    secondaryInk: Color,
    artworkBorder: Color,
    secondaryCircleFill: Color,
    latestReleaseFill: Color,
    latestReleaseBorder: Color,
    contextMenu: AmContextMenuState?,
    appMenuBackdrop: LiquidBackdrop?,
    songActions: SongActions,
    playlistActions: PlaylistActions,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)?,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
) {
    val releaseShape = remember { AmShapes.PreviewCard.toHardwareClipShape() }
    val releaseSourceKey = "artist_latest_${latestRelease.id}"
    val releaseBoundsRef = remember(releaseSourceKey) { AlbumTileBoundsRef() }
    val openLatestReleaseTile: (Album) -> Unit = { target ->
        val anchor = releaseBoundsRef.toAnchor(
            sourceKey = releaseSourceKey,
            cornerRadiusDp = AmArtworkRadii.DetailHeroDp,
        )
        if (onOpenAlbumWithAnchor != null && anchor != null) {
            onOpenAlbumWithAnchor(target, anchor)
        } else {
            onOpenAlbum(target)
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = ARTIST_CONTENT_HORIZONTAL_PADDING,
                end = ARTIST_CONTENT_HORIZONTAL_PADDING,
                top = 8.dp,
                bottom = 4.dp,
            )
            .testTag("artist_latest_release_card")
            .weiloCardPressFeedback(shape = releaseShape)
            .clip(releaseShape)
            .background(latestReleaseFill, releaseShape)
            .border(width = 0.6.dp, color = latestReleaseBorder, shape = releaseShape)
            .amContextMenuAnchorTrigger(
                onTap = { openLatestReleaseTile(latestRelease) },
                onOpenMenu = { anchorY, anchorBounds ->
                    val releaseSubtitle = latestRelease.year?.takeIf { it > 0 }?.let {
                        "${latestRelease.displayArtist} · $it"
                    } ?: latestRelease.displayArtist
                    contextMenu?.showAlbumMenu(
                        album = latestRelease,
                        anchorYFraction = anchorY,
                        anchorBoundsInRoot = anchorBounds,
                        isDarkSurface = true,
                        ambientPalette = artistArtworkPalette,
                        backdrop = appMenuBackdrop,
                        previewCard = AmContextMenuAlbumPreview(
                            title = latestRelease.title,
                            subtitle = releaseSubtitle,
                            coverRequest = SubsonicCoverRequest.from(latestRelease, CoverArtTier.GRID_400),
                            sourceArtworkBoundsInRoot = releaseBoundsRef.currentUnclippedBoundsInRoot()
                                ?: anchorBounds,
                            sourceCornerRadiusDp = AmArtworkRadii.DetailHeroDp,
                            onPreviewClick = { liveArtworkBounds ->
                                val anchor = releaseBoundsRef.toAnchor(
                                    sourceKey = releaseSourceKey,
                                    cornerRadiusDp = AmArtworkRadii.DetailHeroDp,
                                )?.withFloatingPreviewOpening(
                                    liveArtworkBoundsInRoot = liveArtworkBounds,
                                    cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                                )
                                if (onOpenAlbumWithAnchor != null && anchor != null) {
                                    onOpenAlbumWithAnchor(latestRelease, anchor)
                                    true
                                } else {
                                    onOpenAlbum(latestRelease)
                                    false
                                }
                            },
                        ),
                        onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                        onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                        onOpenDetail = openLatestReleaseTile,
                        onToggleFavorite = songActions::toggleStarAlbum,
                        onAddToPlaylist = playlistActions::addAlbum,
                        onGoToArtists = onGoToArtists,
                    )
                },
            )
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val zoomController = LocalAlbumZoomController.current
        AmCoverArtwork(
            request = SubsonicCoverRequest.from(latestRelease, CoverArtTier.GRID_400),
            contentDescription = latestRelease.title,
            shape = AmArtworkRadii.DetailHeroShape,
            borderColor = artworkBorder,
            onPainterLoaded = { painter ->
                zoomController?.registerSourceCoverPainter(releaseSourceKey, painter)
            },
            modifier = Modifier
                .size(72.dp)
                .albumZoomSourceArtwork(
                    sourceKey = releaseSourceKey,
                    boundsRef = releaseBoundsRef,
                ),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = latestRelease.year?.takeIf { it > 0 }?.let {
                    stringResource(R.string.bm_artist_latest_release_year, it)
                } ?: stringResource(R.string.bm_artist_latest_release),
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                color = eyebrowInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = latestRelease.title,
                style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
                color = primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (latestRelease.songCount > 0) {
                    stringResource(R.string.bm_tracks_count, latestRelease.songCount)
                } else {
                    latestRelease.displayArtist
                },
                style = AmTheme.typography.caption1,
                color = secondaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        LiquidGlassCircleButton(
            onClick = { onPlayAlbumQuick(latestRelease, AlbumQuickPlayMode.PLAY_NOW) },
            contentDescription = stringResource(R.string.bm_artist_play_latest_a11y),
            size = 36.dp,
            style = LiquidGlassStyle.ON_ARTWORK,
            tintColor = secondaryCircleFill,
            backdrop = null,
        ) {
            Image(
                painter = rememberVectorPainter(AmIcons.Play),
                contentDescription = null,
                colorFilter = ColorFilter.tint(primaryInk),
                modifier = Modifier
                    .size(14.dp)
                    .offset(x = 1.dp),
            )
        }
    }
}

@Composable
internal fun ArtistSongsSectionHeader(
    songCount: Int,
    primaryInk: Color,
    secondaryInk: Color,
    title: String = stringResource(R.string.artist_top_songs_section),
    canToggleExpand: Boolean = false,
    isExpanded: Boolean = false,
    onToggleExpand: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = ARTIST_CONTENT_HORIZONTAL_PADDING,
                end = ARTIST_CONTENT_HORIZONTAL_PADDING,
                top = 18.dp,
                bottom = 10.dp,
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = AmTheme.typography.title2.copy(
                fontSize = 21.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = primaryInk,
        )
        if (canToggleExpand && onToggleExpand != null) {
            val toggleInteraction = remember { MutableInteractionSource() }
            Text(
                text = stringResource(
                    if (isExpanded) R.string.artist_top_songs_show_less else R.string.artist_top_songs_see_all,
                ),
                style = AmTheme.typography.subhead.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
                color = primaryInk.copy(alpha = 0.84f),
                modifier = Modifier
                    .clip(AmHardwareShapes.Capsule)
                    .weiloTrackRowPressFeedback(
                        shape = AmHardwareShapes.Capsule,
                        interactionSource = toggleInteraction,
                        tint = primaryInk,
                        alpha = 0.16f,
                    )
                    .clickable(
                        interactionSource = toggleInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = onToggleExpand,
                    )
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag("artist_top_songs_toggle"),
            )
        } else {
            Text(
                text = stringResource(R.string.bm_tracks_count_compact, songCount),
                style = AmTheme.typography.caption1.tabularNumbers.copy(
                    fontWeight = FontWeight.Medium,
                ),
                color = secondaryInk,
                modifier = Modifier.testTag("artist_songs_count_label"),
            )
        }
    }
}

@Composable
internal fun ArtistSongRowItem(
    song: Song,
    rowKey: String,
    showBottomDivider: Boolean,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isNavTransitioning: Boolean,
    findAlbumById: (String) -> Album?,
    artistArtworkPalette: ArtworkPalette,
    primaryInk: Color,
    secondaryInk: Color,
    artworkBorder: Color,
    favoriteActiveTint: Color,
    contextMenu: AmContextMenuState?,
    appMenuBackdrop: LiquidBackdrop?,
    songActions: SongActions,
    playlistActions: PlaylistActions,
    onPlaySong: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
) {
    val coverRequest = remember(song) {
        SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240)
    }
    val openSongMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
        contextMenu?.showSongMenu(
            song = song,
            anchorYFraction = anchorY,
            anchorBoundsInRoot = anchorBounds,
            isDarkSurface = true,
            ambientPalette = artistArtworkPalette,
            backdrop = appMenuBackdrop,
            accentColor = favoriteActiveTint,
            showQueueActions = true,
            onPlayNext = songActions::playNext,
            onPlayLater = songActions::playLater,
            onToggleStar = songActions::toggleStar,
            onShare = songActions::shareSong,
            onAddToPlaylist = { playlistActions.add(listOf(it)) },
            onGoToAlbum = { srv, albumId ->
                if (albumId.isNotBlank()) {
                    val matched = findAlbumById(albumId)
                        ?: Album(
                            id = albumId,
                            serverId = srv,
                            title = song.albumTitle?.takeIf { it.isNotBlank() } ?: song.title,
                            displayArtist = song.displayArtist,
                            coverArtId = song.coverArtId,
                        )
                    onOpenAlbum(matched)
                }
            },
            onGoToArtists = onGoToArtists,
            onShowMediaInfo = songActions::showMediaInfo,
            onRateSong = songActions.rateSongCallbackFor(song),
        )
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        TrackSwipeActionRow(
            itemKey = rowKey,
            song = song,
            onPlayNext = { songActions.playNext(song) },
            onPlayLater = { songActions.playLater(song) },
            onToggleFavorite = { songActions.toggleStar(song) },
            onAddToPlaylist = { playlistActions.add(listOf(song)) },
            idleIconTint = primaryInk.copy(alpha = 0.78f),
            armedIconTint = favoriteActiveTint,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING)
                    .heightIn(min = 54.dp)
                    .testTag("artist_song_row_${song.id}")
                    .weiloTrackRowPressFeedback(
                        shape = AmShapes.ArtworkCard,
                        tint = primaryInk,
                        alpha = 0.14f,
                    )
                    .amContextMenuAnchorTrigger(
                        onTap = onPlaySong,
                        onOpenMenu = openSongMenu,
                    )
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AmCoverArtwork(
                    request = coverRequest,
                    contentDescription = song.title,
                    shape = AmShapes.ArtworkThumb,
                    borderColor = artworkBorder,
                    deferColdLoad = isNavTransitioning,
                    modifier = Modifier.size(44.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = song.title,
                        style = AmTheme.typography.body.copy(
                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = primaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val songSubtitle = remember(song.albumTitle, song.displayArtist) {
                        song.albumTitle?.trim()?.takeIf { it.isNotEmpty() } ?: song.displayArtist
                    }
                    if (songSubtitle.isNotEmpty()) {
                        Text(
                            text = songSubtitle,
                            style = AmTheme.typography.caption1,
                            color = secondaryInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (isCurrent) {
                    AmNowPlayingEqualizerBars(
                        isPlaying = isPlaying,
                        barColor = primaryInk,
                    )
                }
                AmTrackMoreButton(
                    tint = secondaryInk,
                    onOpenMenu = openSongMenu,
                    testTag = "artist_song_more_${song.id}",
                )
            }
        }
        if (showBottomDivider) {
            AmHairlineDivider(
                startIndent = ARTIST_CONTENT_HORIZONTAL_PADDING + 54.dp,
                endIndent = ARTIST_CONTENT_HORIZONTAL_PADDING,
                color = artworkBorder,
            )
        }
    }
}

@Composable
internal fun ArtistSongsPaginationFooter(
    isLoadingMoreSongs: Boolean,
    hasMoreSongs: Boolean,
    loadMoreSongsError: String?,
    onLoadMoreSongs: (() -> Unit)?,
    primaryInk: Color,
    secondaryInk: Color,
    secondaryCircleFill: Color,
) {
    val songFooterButtonColors = weiloMochiButtonColors(style = MochiButtonStyle.Tonal).copy(
        container = secondaryCircleFill,
        content = primaryInk,
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING,
                vertical = 10.dp,
            )
            .testTag("artist_songs_pagination_footer"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (isLoadingMoreSongs) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WeiloMochiActivityIndicator(size = 16.dp, color = primaryInk)
                Text(
                    text = stringResource(R.string.playlist_songs_loading_more),
                    style = AmTheme.typography.caption1,
                    color = secondaryInk,
                )
            }
        } else if (hasMoreSongs && onLoadMoreSongs != null) {
            if (!loadMoreSongsError.isNullOrBlank()) {
                Text(
                    text = loadMoreSongsError,
                    style = AmTheme.typography.caption1.copy(
                        textAlign = TextAlign.Center,
                    ),
                    color = secondaryInk,
                )
            }
            WeiloMochiButton(
                onClick = onLoadMoreSongs,
                style = MochiButtonStyle.Tonal,
                colors = songFooterButtonColors,
                yieldToScroll = true,
                minHeight = 40.dp,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                modifier = Modifier.testTag("artist_load_more_songs_btn"),
            ) {
                Text(
                    text = stringResource(
                        if (!loadMoreSongsError.isNullOrBlank()) {
                            R.string.playlist_songs_retry_load_more
                        } else {
                            R.string.playlist_songs_load_more
                        },
                    ),
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = primaryInk,
                )
            }
        }
    }
}
