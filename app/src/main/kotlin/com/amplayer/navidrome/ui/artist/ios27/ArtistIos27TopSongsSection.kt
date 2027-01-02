package com.amplayer.navidrome.ui.artist.ios27

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.artist.ArtistExplicitBadge
import com.amplayer.navidrome.ui.artist.ArtistSongRowActions
import com.amplayer.navidrome.ui.artist.ArtistTopSongsUiState
import com.amplayer.navidrome.ui.artist.formatArtistSongSubtitle
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import com.amplayer.navidrome.ui.showSongMenu
import ui.feice.mochi.basic.Text

@Composable
internal fun ArtistIos27TopSongsSection(
    state: ArtistTopSongsUiState,
    metrics: ArtistIos27LayoutMetrics,
    actions: ArtistSongRowActions,
    modifier: Modifier = Modifier,
    topPadding: Dp = 25.dp,
    titleOverride: String? = null,
) {
    if (state.songs.isEmpty()) return
    val visibleSongs = remember(state.songs) { state.songs.take(IOS27_TOP_SONGS_PREVIEW_LIMIT) }
    val showChevron = state.songs.size > IOS27_TOP_SONGS_PREVIEW_LIMIT || state.hasMoreSongs
    val sectionTitle = titleOverride?.takeIf { it.isNotBlank() } ?: stringResource(
        if (state.isRankedTopSongs) R.string.artist_top_songs_section else R.string.artist_songs_plain_section,
    )
    val dividerStartIndent = metrics.horizontalPadding + metrics.songCoverSize + metrics.songTextGap

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = topPadding)
            .testTag("artist_ios27_top_songs_section")
            .automationTarget(
                id = "library.artist.detail.top_songs",
                type = AutomationTargetType.SECTION,
                label = sectionTitle,
                onClick = if (showChevron) actions.onOpenAllSongs else null,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = metrics.horizontalPadding,
                    end = metrics.horizontalPadding,
                    // Song rows include 4.dp vertical padding, so 11.dp here yields 15.dp to Row 1 cover top.
                    bottom = (metrics.sectionHeaderToContentGap - 4.dp).coerceAtLeast(8.dp),
                )
                .then(
                    if (showChevron) {
                        Modifier.clickable(role = Role.Button, onClick = actions.onOpenAllSongs)
                    } else {
                        Modifier
                    },
                )
                .testTag("artist_ios27_top_songs_header"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = sectionTitle,
                style = AmTheme.typography.title2.copy(
                    fontSize = 19.sp,
                    lineHeight = 23.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = state.primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (showChevron) {
                Image(
                    painter = rememberVectorPainter(WeiloMochiIcons.chevronForward()),
                    contentDescription = null,
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .size(15.dp),
                    colorFilter = ColorFilter.tint(state.secondaryInk),
                )
            }
        }

        visibleSongs.forEachIndexed { index, song ->
            ArtistIos27TopSongRow(
                song = song,
                index = index,
                state = state,
                metrics = metrics,
                actions = actions,
            )
            if (index < visibleSongs.lastIndex) {
                AmHairlineDivider(
                    startIndent = dividerStartIndent,
                    endIndent = metrics.horizontalPadding,
                    color = state.dividerColor,
                )
            }
        }
    }
}

@Composable
private fun ArtistIos27TopSongRow(
    song: Song,
    index: Int,
    state: ArtistTopSongsUiState,
    metrics: ArtistIos27LayoutMetrics,
    actions: ArtistSongRowActions,
    modifier: Modifier = Modifier,
) {
    val contextMenu = LocalAmContextMenuState.current
    val songActions = LocalSongActions.current
    val playlistActions = LocalPlaylistActions.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val coverRequest = remember(song) { SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240) }
    val isCurrent = song.id == state.currentPlayingSongId
    val isPlayingCurrent = isCurrent && state.isPlaying
    val openSongMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
        showIos27ArtistSongMenu(
            contextMenu = contextMenu,
            song = song,
            anchorY = anchorY,
            anchorBounds = anchorBounds,
            state = state,
            actions = actions,
            songActions = songActions,
            playlistActions = playlistActions,
            backdrop = appMenuBackdrop,
        )
    }

    val rowInteraction = remember { MutableInteractionSource() }
    val rowIndication = amTrackRowPressIndication(tint = state.primaryInk)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = metrics.songRowMinHeight)
            .testTag("artist_top_song_row_${song.id}")
            .padding(
                start = metrics.horizontalPadding,
                end = (metrics.horizontalPadding - 8.dp).coerceAtLeast(8.dp),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = metrics.songRowMinHeight)
                .clip(AmHardwareShapes.SearchField)
                .clickable(
                    interactionSource = rowInteraction,
                    indication = rowIndication,
                    onClick = { actions.onPlaySongAtIndex(index) },
                )
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AmCoverArtwork(
                request = coverRequest,
                contentDescription = song.title,
                shape = RoundedCornerShape(metrics.songCoverRadius),
                borderColor = state.artworkBorder,
                modifier = Modifier.size(metrics.songCoverSize),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = metrics.songTextGap),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = song.title,
                        style = AmTheme.typography.body.copy(
                            fontSize = 16.sp,
                            lineHeight = 20.sp,
                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (isPlayingCurrent) AmTheme.colors.brandPrimary else state.primaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (song.isExplicit) {
                        Spacer(modifier = Modifier.width(4.dp))
                        ArtistExplicitBadge()
                    }
                    if (isCurrent) {
                        Spacer(modifier = Modifier.width(6.dp))
                        AmNowPlayingEqualizerBars(
                            isPlaying = state.isPlaying,
                            barColor = if (isPlayingCurrent) AmTheme.colors.brandPrimary else state.secondaryInk,
                            size = 14.dp,
                            barCount = 3,
                        )
                    }
                }
                val subtitle = remember(song) { formatArtistSongSubtitle(song) }
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = AmTheme.typography.caption1.copy(
                            fontSize = 13.5.sp,
                            lineHeight = 16.sp,
                        ),
                        color = state.secondaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        AmTrackMoreButton(
            tint = state.secondaryInk,
            onOpenMenu = openSongMenu,
            modifier = Modifier.size(40.dp),
            testTag = "artist_top_song_more_${song.id}",
        )
    }
}

private fun showIos27ArtistSongMenu(
    contextMenu: AmContextMenuState?,
    song: Song,
    anchorY: Float,
    anchorBounds: Rect,
    state: ArtistTopSongsUiState,
    actions: ArtistSongRowActions,
    songActions: SongActions,
    playlistActions: PlaylistActions,
    backdrop: LiquidBackdrop?,
) {
    val onGoToAlbum: ((ServerId, String) -> Unit)? = actions.onGoToAlbum?.let { openAlbum ->
        { serverId, albumId ->
            if (albumId.isNotBlank()) {
                openAlbum(
                    Album(
                        id = albumId,
                        serverId = serverId,
                        title = song.albumTitle?.takeIf { it.isNotBlank() } ?: song.title,
                        displayArtist = song.displayArtist,
                        coverArtId = song.coverArtId,
                    ),
                )
            }
        }
    }
    contextMenu?.showSongMenu(
        song = song,
        anchorYFraction = anchorY,
        anchorBoundsInRoot = anchorBounds,
        isDarkSurface = state.isDarkSurface,
        backdrop = backdrop,
        showQueueActions = true,
        onPlayNext = songActions::playNext,
        onPlayLater = songActions::playLater,
        onToggleStar = songActions::toggleStar,
        onShare = songActions::shareSong,
        onAddToPlaylist = { targetSong -> playlistActions.add(listOf(targetSong)) },
        onGoToAlbum = onGoToAlbum,
        onGoToArtists = actions.onGoToArtists,
        onShowMediaInfo = songActions::showMediaInfo,
        onRateSong = songActions.rateSongCallbackFor(song),
    )
}
