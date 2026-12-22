package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.*
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.cover.*
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.common.*
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.showSongMenu
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import kotlinx.coroutines.flow.first
import ui.feice.mochi.basic.Text

@Composable
internal fun ArtistTopSongsRail(
    state: ArtistTopSongsUiState,
    metrics: ArtistLayoutMetrics,
    listState: LazyListState,
    actions: ArtistSongRowActions,
    modifier: Modifier = Modifier,
) {
    val columns = remember(state.songs) { chunkTopSongsIntoColumns(state.songs) }
    val flingBehavior = rememberSnapFlingBehavior(lazyListState = listState, snapPosition = SnapPosition.Start)
    LaunchedEffect(listState, columns.size, state.hasMoreSongs, state.isLoadingMoreSongs, state.loadMoreSongsError) {
        if (columns.isEmpty() || !state.hasMoreSongs || state.isLoadingMoreSongs) return@LaunchedEffect
        if (state.loadMoreSongsError != null) return@LaunchedEffect
        val loadMore = actions.onLoadMoreSongs ?: return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .first { lastVisible -> lastVisible >= columns.lastIndex - 1 }
        loadMore()
    }
    Column(modifier = modifier.fillMaxWidth()) {
        ArtistSectionHeader(
            title = stringResource(
                if (state.isRankedTopSongs) R.string.artist_top_songs_section else R.string.artist_songs_plain_section,
            ),
            showChevron = true,
            onClick = actions.onOpenAllSongs,
            metrics = metrics,
            primaryInk = state.primaryInk,
            secondaryInk = state.secondaryInk,
        )
        LazyRow(
            modifier = Modifier.fillMaxWidth().testTag("artist_top_songs_rail"),
            state = listState,
            contentPadding = PaddingValues(horizontal = metrics.horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(metrics.cardSpacing),
            flingBehavior = flingBehavior,
        ) {
            itemsIndexed(
                items = columns,
                key = { index, column -> "artist_top_songs_col_${index}_${column.firstOrNull()?.value?.id.orEmpty()}" },
                contentType = { _, _ -> "artist_top_songs_column" },
            ) { _, column ->
                Column(modifier = Modifier.width(metrics.largeColumnWidth), verticalArrangement = Arrangement.Top) {
                    column.forEachIndexed { rowIndex, indexedSong ->
                        ArtistTopSongRow(indexedSong.value, indexedSong.index, state, metrics, actions)
                        if (rowIndex < column.lastIndex) {
                            AmHairlineDivider(
                                startIndent = metrics.songCoverSize + metrics.songTextGap,
                                endIndent = 0.dp,
                                color = state.dividerColor,
                            )
                        }
                    }
                }
            }
            if (state.isLoadingMoreSongs) {
                item(key = "artist_top_songs_trailing_spinner", contentType = "artist_top_songs_trailing_spinner") {
                    Box(modifier = Modifier.width(40.dp).height(112.dp), contentAlignment = Alignment.Center) {
                        WeiloMochiActivityIndicator(size = 16.dp, color = state.secondaryInk)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ArtistTopSongRow(
    song: Song,
    index: Int,
    state: ArtistTopSongsUiState,
    metrics: ArtistLayoutMetrics,
    actions: ArtistSongRowActions,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 0.dp,
) {
    val contextMenu = LocalAmContextMenuState.current
    val songActions = LocalSongActions.current
    val playlistActions = LocalPlaylistActions.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val coverRequest = remember(song) { SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240) }
    val isCurrent = song.id == state.currentPlayingSongId
    val isPlayingCurrent = isCurrent && state.isPlaying
    val openSongMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
        showArtistSongMenu(
            contextMenu, song, anchorY, anchorBounds, state, actions,
            songActions, playlistActions, appMenuBackdrop,
        )
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding)
            .heightIn(min = metrics.songRowHeight)
            .testTag("artist_top_song_row_${song.id}")
            .amContextMenuAnchorTrigger(onTap = { actions.onPlaySongAtIndex(index) }, onOpenMenu = openSongMenu)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AmCoverArtwork(
            request = coverRequest,
            contentDescription = song.title,
            shape = RoundedCornerShape(metrics.songCoverCornerRadius),
            borderColor = state.artworkBorder,
            modifier = Modifier.size(metrics.songCoverSize),
        )
        Column(modifier = Modifier.weight(1f).padding(start = metrics.songTextGap), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                    style = AmTheme.typography.caption1.copy(fontSize = 13.5.sp, lineHeight = 16.sp),
                    color = state.secondaryInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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

@Composable
private fun ArtistExplicitBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.size(14.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFF8E8E93)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "E",
            style = AmTheme.typography.caption1.copy(fontSize = 9.sp, lineHeight = 10.sp, fontWeight = FontWeight.Bold),
            color = Color.White,
            maxLines = 1,
        )
    }
}

private fun showArtistSongMenu(
    contextMenu: AmContextMenuState?,
    song: Song,
    anchorY: Float,
    anchorBounds: Rect,
    state: ArtistTopSongsUiState,
    actions: ArtistSongRowActions,
    songActions: SongActions,
    playlistActions: PlaylistActions,
    backdrop: LiquidBackdrop?,
) : Unit {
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
