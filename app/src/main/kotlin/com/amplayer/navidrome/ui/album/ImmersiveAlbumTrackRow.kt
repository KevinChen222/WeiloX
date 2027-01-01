package com.amplayer.navidrome.ui.album

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.automation.ui.uiAutomationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.AlbumMetadataFormatter
import com.amplayer.navidrome.ui.SongDownloadActionOutcome
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import com.amplayer.navidrome.ui.resolveSongDownloadActionOutcome
import com.amplayer.navidrome.ui.showNotice
import com.amplayer.navidrome.ui.showSongMenu
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.Text

internal val ALBUM_TRACK_NUMBER_SLOT_WIDTH = 26.dp
internal val ALBUM_TRACK_NUMBER_TITLE_GAP = 10.dp
internal val ALBUM_TRACK_DIVIDER_START_INDENT =
    ALBUM_CONTENT_HORIZONTAL_PADDING + ALBUM_TRACK_NUMBER_SLOT_WIDTH + ALBUM_TRACK_NUMBER_TITLE_GAP
internal val ALBUM_TRACK_ROW_HEIGHT = 52.dp
internal val ALBUM_TRACK_MORE_END_PADDING = 10.dp

/**
 * Computes the horizontal track-number slot width for an album so 2-digit tabular indices
 * (`20`–`99`), 3-digit (`100+`), and 4-digit (`1000+`) never clip while keeping the left star
 * gutter gap >= 5.dp.
 */
internal fun resolveAlbumTrackNumberSlotWidth(maxTrackNumberLabelLength: Int): Dp = when {
    maxTrackNumberLabelLength <= 2 -> ALBUM_TRACK_NUMBER_SLOT_WIDTH
    maxTrackNumberLabelLength == 3 -> 34.dp
    maxTrackNumberLabelLength == 4 -> 44.dp
    else -> (44 + (maxTrackNumberLabelLength.coerceAtMost(6) - 4) * 10).dp
}

internal fun resolveAlbumTrackNumberSlotWidthForDiscGroups(
    discGroups: List<Map.Entry<Int, List<Song>>>,
): Dp {
    var maxDigits = 0
    discGroups.forEach { (_, discSongs) ->
        discSongs.forEachIndexed { localIdx, song ->
            val labelLen = AlbumMetadataFormatter.formatTrackNumber(
                trackNumber = song.trackNumber,
                fallbackZeroBasedIndex = localIdx,
            ).length
            if (labelLen > maxDigits) maxDigits = labelLen
        }
    }
    return resolveAlbumTrackNumberSlotWidth(maxDigits)
}

internal fun resolveAlbumTrackDividerStartIndent(trackNumberSlotWidth: Dp): Dp =
    ALBUM_CONTENT_HORIZONTAL_PADDING + trackNumberSlotWidth + ALBUM_TRACK_NUMBER_TITLE_GAP

/**
 * Returns the trimmed track artist subtitle to display underneath the track title when the
 * track's artist is non-blank and differs from the album's artist (case-insensitive trimmed
 * comparison), matching Apple Music compilation/featuring style.
 */
internal fun resolveAlbumTrackArtistSubtitle(
    trackArtist: String?,
    albumArtist: String?,
): String? {
    val trimmedTrackArtist = trackArtist?.trim().orEmpty()
    if (trimmedTrackArtist.isEmpty()) return null
    val trimmedAlbumArtist = albumArtist?.trim().orEmpty()
    if (trimmedAlbumArtist.isNotEmpty() && trimmedTrackArtist.equals(trimmedAlbumArtist, ignoreCase = true)) {
        return null
    }
    return trimmedTrackArtist
}

private class TrackRowBoundsHolder {
    var coordinates: LayoutCoordinates? = null

    fun resolve(rootHeightPx: Int): Pair<Float, Rect?> {
        val attached = coordinates?.takeIf { it.isAttached } ?: return 0.45f to null
        val bounds = attached.boundsInRoot()
        val rootHeight = rootHeightPx.coerceAtLeast(1).toFloat()
        val centerY = bounds.top + bounds.height * 0.5f
        val fraction = (centerY / rootHeight).coerceIn(0.05f, 0.95f)
        return fraction to bounds
    }
}

internal data class AlbumTrackRowIdentity(
    val rowKey: String,
    val entryId: String,
    val occurrence: Int = 1,
)

@Composable
internal fun AlbumTrackSwipeRowItem(
    identity: AlbumTrackRowIdentity,
    localIdx: Int,
    showBottomDivider: Boolean,
    album: Album,
    song: Song,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isLightBackdrop: Boolean,
    primaryInk: Color,
    secondaryInk: Color,
    trackMoreInk: Color,
    hairlineDivider: Color,
    ambientPalette: ArtworkPalette,
    isSongDownloaded: Boolean,
    contextMenu: AmContextMenuState?,
    appMenuBackdrop: LiquidBackdrop?,
    toastController: WeiloToastController,
    playlistActions: PlaylistActions,
    onPlay: () -> Unit,
    onPlaySingleSongOnly: ((Song) -> Unit)?,
    onPlayNext: (Song) -> Unit,
    onPlayLater: (Song) -> Unit,
    onToggleStar: (Song) -> Unit,
    onDownloadSong: ((Song) -> Unit)?,
    onScrollToTop: () -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onShowMediaInfo: (Song) -> Unit,
    onOpenLyricsShare: ((Song) -> Unit)?,
    trackNumberSlotWidth: Dp = ALBUM_TRACK_NUMBER_SLOT_WIDTH,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val songActions = LocalSongActions.current
    val latestIsSongDownloaded by rememberUpdatedState(isSongDownloaded)
    val openSongContextMenu: (Float, Rect?, String?) -> Unit = { anchorY, anchorBounds, anchorId ->
        contextMenu?.showSongMenu(
            song = song,
            anchorYFraction = anchorY,
            anchorBoundsInRoot = anchorBounds,
            anchorId = anchorId,
            isDarkSurface = !isLightBackdrop,
            ambientPalette = ambientPalette,
            backdrop = appMenuBackdrop,
            context = context,
            toastController = toastController,
            isDownloaded = isSongDownloaded,
            accentColor = colors.brandPrimary,
            albumSubtitleFallback = album.title,
            onPlaySingleSongOnly = onPlaySingleSongOnly,
            onPlayNext = { target ->
                onPlayNext(target)
                toastController.showSuccess(
                    context.getString(R.string.bm_toast_added_play_next),
                    target.title,
                )
            },
            onPlayLater = { target ->
                onPlayLater(target)
                toastController.showSuccess(
                    context.getString(R.string.bm_toast_added_play_later),
                    target.title,
                )
            },
            showQueueActions = true,
            onRateSong = songActions.rateSongCallbackFor(song),
            onToggleStar = { target ->
                onToggleStar(target)
                toastController.showSuccess(
                    context.getString(
                        if (target.isStarred) R.string.bm_toast_unfavorited else R.string.bm_toast_favorited,
                    ),
                    target.title,
                )
            },
            onDownload = { target ->
                val outcome = resolveSongDownloadActionOutcome(
                    isLocalFolder = target.serverId.isLocalFolderId,
                    isDownloaded = if (target.id == song.id) latestIsSongDownloaded else isSongDownloaded,
                    canDownload = onDownloadSong != null,
                )
                if (outcome == SongDownloadActionOutcome.START_DOWNLOAD) {
                    onDownloadSong?.invoke(target)
                }
                outcome.showNotice(toastController, context)
            },
            onShare = { target ->
                songActions.shareSong(target)
            },
            onAddToPlaylist = { playlistActions.add(listOf(it)) },
            onGoToAlbum = { _, _ -> onScrollToTop() },
            onGoToArtists = onGoToArtists,
            onShowMediaInfo = onShowMediaInfo,
            onShareLyrics = {
                if (onOpenLyricsShare != null) {
                    onOpenLyricsShare(song)
                } else {
                    toastController.showInfo(
                        context.getString(R.string.bm_toast_share_lyrics_in_player),
                    )
                }
            },
        )
    }
    TrackSwipeActionRow(
        itemKey = identity.rowKey,
        song = song,
        onPlayNext = { onPlayNext(song) },
        onPlayLater = { onPlayLater(song) },
        onToggleFavorite = { onToggleStar(song) },
        onAddToPlaylist = { playlistActions.add(listOf(song)) },
        onDownloadOffline = onDownloadSong?.let { download -> { download(song) } },
        isDownloadSupported = onDownloadSong != null && !song.serverId.isLocalFolderId,
        idleIconTint = primaryInk.copy(alpha = 0.78f),
        armedIconTint = colors.brandPrimary,
    ) {
        ImmersiveAlbumTrackRow(
            trackNumberLabel = AlbumMetadataFormatter.formatTrackNumber(
                trackNumber = song.trackNumber,
                fallbackZeroBasedIndex = localIdx,
            ),
            trackNumberSlotWidth = trackNumberSlotWidth,
            song = song,
            albumDisplayArtist = album.displayArtist,
            isCurrent = isCurrent,
            isPlaying = isPlaying,
            primaryColor = primaryInk,
            secondaryColor = secondaryInk,
            moreIconColor = trackMoreInk,
            isLightBackdrop = isLightBackdrop,
            onPlay = onPlay,
            onOpenContextMenu = openSongContextMenu,
            entryId = identity.entryId,
            occurrence = identity.occurrence,
        )
    }
    if (showBottomDivider) {
        AmHairlineDivider(
            startIndent = resolveAlbumTrackDividerStartIndent(trackNumberSlotWidth),
            endIndent = ALBUM_CONTENT_HORIZONTAL_PADDING,
            color = hairlineDivider,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ImmersiveAlbumTrackRow(
    trackNumberLabel: String,
    song: Song,
    isCurrent: Boolean,
    isPlaying: Boolean,
    primaryColor: Color,
    secondaryColor: Color,
    moreIconColor: Color,
    isLightBackdrop: Boolean,
    onPlay: () -> Unit,
    onOpenContextMenu: (Float, Rect?, String?) -> Unit,
    trackNumberSlotWidth: Dp = ALBUM_TRACK_NUMBER_SLOT_WIDTH,
    albumDisplayArtist: String? = null,
    entryId: String = song.id,
    occurrence: Int = 1,
) {
    val view = LocalView.current
    val boundsHolder = remember { TrackRowBoundsHolder() }
    val rowInteraction = remember { MutableInteractionSource() }
    val rowIndication = amTrackRowPressIndication(
        tint = if (isLightBackdrop) Color.Black else Color.White,
        alpha = if (isLightBackdrop) 0.08f else 0.12f,
    )
    val trackMenuAnchorId = "track_menu_${song.id}"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ALBUM_TRACK_ROW_HEIGHT)
            .testTag("track_row_${song.id}")
            .uiAutomationTarget(
                targetId = "library.album.detail.track",
                role = "listitem",
                label = song.title,
                dataId = song.id,
                entryId = entryId,
                occurrence = occurrence,
                selected = isCurrent,
                onClick = onPlay,
                onLongClick = {
                    val (fraction, bounds) = boundsHolder.resolve(view.height)
                    onOpenContextMenu(fraction, bounds, trackMenuAnchorId)
                },
            )
            .onGloballyPositioned { coords ->
                boundsHolder.coordinates = coords
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Keep row tap/long-press separate from the trailing `•••` Liquid Menu trigger so
        // combinedClickable (Main pass) never intercepts liquidMenuTrigger's Final-pass quick tap.
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = ALBUM_TRACK_ROW_HEIGHT)
                .clip(AmHardwareShapes.SearchField)
                .weiloTrackRowPressFeedback(
                    shape = AmHardwareShapes.SearchField,
                    tint = if (isLightBackdrop) Color.Black else Color.White,
                    alpha = if (isLightBackdrop) 0.08f else 0.12f,
                )
                .combinedClickable(
                    interactionSource = rowInteraction,
                    indication = rowIndication,
                    onClick = onPlay,
                    onLongClick = {
                        val (fraction, bounds) = boundsHolder.resolve(view.height)
                        onOpenContextMenu(fraction, bounds, null)
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left outer gutter (0..20dp) reserved for the starred Mochi Star indicator (centered at x=10dp)
            Box(
                modifier = Modifier.width(ALBUM_CONTENT_HORIZONTAL_PADDING),
                contentAlignment = Alignment.Center,
            ) {
                if (song.isStarred) {
                    Image(
                        painter = rememberVectorPainter(WeiloMochiIcons.star(selected = true)),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(secondaryColor),
                        modifier = Modifier
                            .size(10.dp)
                            .testTag("track_row_star_${song.id}"),
                    )
                }
            }

            // Track number slot centered within [trackNumberSlotWidth], followed by 10dp gap before title
            Box(
                modifier = Modifier.width(trackNumberSlotWidth),
                contentAlignment = Alignment.Center,
            ) {
                if (isCurrent) {
                    AmNowPlayingEqualizerBars(
                        isPlaying = isPlaying,
                        barColor = primaryColor,
                        modifier = Modifier
                            .semantics(mergeDescendants = true) {}
                            .testTag("now_playing_equalizer"),
                    )
                } else {
                    Text(
                        text = trackNumberLabel,
                        style = AmTheme.typography.body.copy(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Normal,
                        ).tabularNumbers,
                        color = secondaryColor,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            Spacer(modifier = Modifier.width(ALBUM_TRACK_NUMBER_TITLE_GAP))

            val artistSubtitle = remember(song.displayArtist, albumDisplayArtist) {
                resolveAlbumTrackArtistSubtitle(
                    trackArtist = song.displayArtist,
                    albumArtist = albumDisplayArtist,
                )
            }
            if (artistSubtitle == null) {
                Text(
                    text = song.title,
                    style = AmTheme.typography.body.copy(
                        fontSize = 16.sp,
                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = primaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = song.title,
                        style = AmTheme.typography.body.copy(
                            fontSize = 16.sp,
                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = primaryColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = artistSubtitle,
                        style = AmTheme.typography.caption1.copy(
                            fontSize = 13.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Normal,
                        ),
                        color = secondaryColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("track_row_artist_${song.id}"),
                    )
                }
            }
        }

        AmTrackMoreButton(
            tint = moreIconColor,
            anchorId = trackMenuAnchorId,
            testTag = trackMenuAnchorId,
            onOpenMenu = { anchorY, bounds ->
                onOpenContextMenu(anchorY, bounds, trackMenuAnchorId)
            },
            modifier = Modifier
                .padding(end = ALBUM_TRACK_MORE_END_PADDING)
                .automationTarget(
                    id = "library.album.detail.track_more",
                    type = AutomationTargetType.BUTTON,
                    label = song.title,
                    dataId = song.id,
                    entryId = entryId,
                    occurrence = occurrence,
                    onClick = {
                        val (fraction, bounds) = boundsHolder.resolve(view.height)
                        onOpenContextMenu(fraction, bounds, trackMenuAnchorId)
                    },
                ),
        )
    }
}
