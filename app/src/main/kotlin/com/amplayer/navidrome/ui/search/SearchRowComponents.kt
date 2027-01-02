package com.amplayer.navidrome.ui.search

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidmenu.liquidMenuPressAnticipation
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.common.captureEntityPreviewTriggerBounds
import com.amplayer.navidrome.ui.common.formatEpisodeMetaLine
import com.amplayer.navidrome.ui.common.formatPodcastCompactMeta
import com.amplayer.navidrome.ui.common.formatPodcastSubtitle
import com.amplayer.navidrome.ui.common.fromPodcast
import com.amplayer.navidrome.ui.common.toPreviewCard
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomPodcastOpener
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandParentRoute
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.MochiCardExpandKey
import com.amplayer.navidrome.ui.navigation.MochiCardExpandSharedSlot
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSharedSource
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSource
import com.amplayer.navidrome.ui.navigation.withFloatingPreviewOpening
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginSearchUiState
import androidx.annotation.StringRes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.ui.showAlbumMenu
import com.amplayer.navidrome.ui.showPodcastMenu
import com.amplayer.navidrome.ui.showSongMenu
import kotlin.math.abs
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.MochiBlurText
import ui.feice.mochi.effect.content.MochiBlurTransitions

internal enum class SearchScopeFilter(
    val label: String,
    @StringRes val labelRes: Int,
) {
    ALL("All", R.string.bm_search_scope_all),
    ARTISTS("Artists", R.string.bm_search_scope_artists),
    ALBUMS("Albums", R.string.bm_search_scope_albums),
    SONGS("Songs", R.string.bm_search_scope_songs),
}

private val GenreGradientPalettes: List<Pair<Color, Color>> = listOf(
    Color(0xFFFA233B) to Color(0xFFFF6A5B),
    Color(0xFF5856D6) to Color(0xFFAF52DE),
    Color(0xFF007AFF) to Color(0xFF32ADE6),
    Color(0xFFFF9500) to Color(0xFFFF3B30),
    Color(0xFF30B0C7) to Color(0xFF34C759),
    Color(0xFFE63975) to Color(0xFFFF7A9E),
    Color(0xFF2B6CB0) to Color(0xFF4FD1C5),
    Color(0xFF8E24AA) to Color(0xFFD81B60),
)

internal fun LazyListScope.recentSearchesListItems(
    activeServer: ServerConfig,
    recentSearches: ImmutableList<String>,
    pluginSearchState: PluginSearchUiState,
    onClearRecentSearches: () -> Unit,
    onSelectTerm: (String) -> Unit,
) {
    if (recentSearches.isNotEmpty()) {
        item(key = "recent_searches_header", contentType = "section_header") {
            val colors = AmTheme.colors
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.bm_search_recent_title),
                    style = AmTheme.typography.headline,
                    color = colors.labelPrimary,
                )
                val clearInteractionSource = remember { MutableInteractionSource() }
                Text(
                    text = stringResource(R.string.bm_clear),
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                    color = colors.brandText,
                    modifier = Modifier
                        .testTag("clear_recent_searches")
                        .clip(AmHardwareShapes.SearchField)
                        .weiloTrackRowPressFeedback(
                            shape = AmHardwareShapes.SearchField,
                            interactionSource = clearInteractionSource,
                            tint = colors.brandPrimary,
                        )
                        .clickable(
                            interactionSource = clearInteractionSource,
                            indication = null,
                            onClick = onClearRecentSearches,
                        )
                        .padding(vertical = 2.dp, horizontal = 4.dp),
                )
            }
        }

        itemsIndexed(
            items = recentSearches,
            key = { idx, term -> "recent_term_${idx}_$term" },
            contentType = { _, _ -> "recent_search_row" },
        ) { index, term ->
            val colors = AmTheme.colors
            val recentRowInteraction = remember { MutableInteractionSource() }
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weiloTrackRowPressFeedback(interactionSource = recentRowInteraction)
                        .clickable(
                            interactionSource = recentRowInteraction,
                            indication = null,
                        ) { onSelectTerm(term) }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(colors.surfaceElevated, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = rememberVectorPainter(AmIcons.Search),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(colors.labelSecondary),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = term,
                        style = AmTheme.typography.body,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Image(
                        painter = rememberVectorPainter(AmIcons.ChevronRight),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.labelTertiary),
                        modifier = Modifier.size(14.dp),
                    )
                }
                if (index < recentSearches.lastIndex) {
                    AmHairlineDivider(startIndent = 66.dp)
                }
            }
        }
    } else {
        item(key = "recent_searches_empty", contentType = "search_status") {
            val colors = AmTheme.colors
            Text(
                text = stringResource(
                    when {
                        activeServer.isPlugin && pluginSearchState.supportsAnyPodcastSearch ->
                            R.string.bm_search_hint_plugin_podcast
                        activeServer.isPlugin ->
                            R.string.bm_search_hint_plugin
                        else ->
                            R.string.bm_search_hint_catalog
                    },
                ),
                style = AmTheme.typography.subhead,
                color = colors.labelSecondary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
            )
        }
    }
}

@Composable
internal fun GenreBrowseCard(
    genre: Genre,
    coverRequest: SubsonicCoverRequest?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = GenreGradientPalettes[abs(genre.name.hashCode()) % GenreGradientPalettes.size]
    val cardInteractionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier.height(86.dp).testTag("genre_card_${genre.name}")
            .automationTarget("search.result.item", AutomationTargetType.BUTTON, label = genre.name, dataId = genre.name, entryId = "genre_${genre.name}", onClick = onClick)
            .weiloCardPressFeedback(shape = AmHardwareShapes.GridCard).clip(AmHardwareShapes.GridCard)
            .background(Brush.linearGradient(colors = listOf(palette.first, palette.second)), AmHardwareShapes.GridCard)
            .clickable(interactionSource = cardInteractionSource, indication = null, onClick = onClick)
            .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 14.dp),
    ) {
        if (coverRequest != null) {
            AmCoverArtwork(
                request = coverRequest,
                contentDescription = null,
                shape = AmShapes.ArtworkThumb,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 12.dp, y = 10.dp)
                    .size(58.dp)
                    .graphicsLayer { rotationZ = 18f },
            )
        }
        Text(
            text = genre.name,
            style = AmTheme.typography.headline.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
            ),
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(0.74f),
        )
    }
}

@Composable
internal fun SearchSourceMetaRow(
    sourceName: String,
    statusLabel: String,
) {
    val colors = AmTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = sourceName,
            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
            color = colors.labelSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .testTag("search_source_badge")
                .clip(AmHardwareShapes.Capsule)
                .background(colors.brandContainer, AmHardwareShapes.Capsule)
                .padding(horizontal = 10.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            MochiBlurText(
                text = statusLabel,
                color = colors.brandText,
                style = AmTheme.typography.badgeMicro,
                maxLines = 1,
                transition = MochiBlurTransitions.Subtle,
                contentAlignment = Alignment.Center,
            )
        }
    }
}

internal fun LazyListScope.pluginSearchSongItems(
    songs: List<Song>,
    keyPrefix: String,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onTapSong: (Song) -> Unit,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
    onDismissKeyboard: () -> Unit,
) {
    itemsIndexed(
        items = songs,
        key = { idx, s -> "${keyPrefix}_${idx}_${s.id}" },
        contentType = { _, _ -> "search_song_row" },
    ) { index, song ->
        val colors = AmTheme.colors
        val contextMenu = LocalAmContextMenuState.current
        val playlistActions = LocalPlaylistActions.current
        val songActions = LocalSongActions.current
        val isCurrent = song.id == currentPlayingSongId
        val rowInteraction = remember { MutableInteractionSource() }
        val rowIndication = amTrackRowPressIndication()
        val moreActionsLabel = stringResource(R.string.bm_more_actions)
        val openSongMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
            contextMenu?.showSongMenu(
                song = song,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = anchorBounds,
                onPlayNext = onPlayNextSong,
                onPlayLater = onPlayLaterSong,
                showQueueActions = true,
                onToggleStar = songActions::toggleStar,
                onAddToPlaylist = { target ->
                    onDismissKeyboard()
                    playlistActions.add(listOf(target))
                },
                onGoToAlbum = songActions::goToAlbum,
                onGoToPodcast = songActions::goToPodcast,
                onGoToArtists = songActions::goToArtists,
                onShowMediaInfo = songActions::showMediaInfo,
                onRateSong = songActions.rateSongCallbackFor(song),
            )
        }
        TrackSwipeActionRow(
            itemKey = "${keyPrefix}_${index}_${song.id}",
            song = song,
            onPlayNext = { onPlayNextSong(song) },
            onPlayLater = { onPlayLaterSong(song) },
            onToggleFavorite = { songActions.toggleStar(song) },
            onAddToPlaylist = {
                onDismissKeyboard()
                playlistActions.add(listOf(song))
            },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .automationTarget("search.result.item", AutomationTargetType.BUTTON, label = song.title, dataId = song.id, entryId = "${keyPrefix}_${index}_${song.id}", onClick = { onTapSong(song) })
                    .padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(AmHardwareShapes.SearchField)
                        .clickable(
                            interactionSource = rowInteraction,
                            indication = rowIndication,
                            onClick = { onTapSong(song) },
                        )
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AmCoverArtwork(
                        request = SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240),
                        contentDescription = song.title,
                        shape = AmShapes.ArtworkThumb,
                        modifier = Modifier.size(44.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = song.title,
                            style = AmTheme.typography.body.copy(
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (isCurrent) colors.brandText else colors.labelPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val sub = buildString {
                            append(song.displayArtist)
                            val albumName = song.albumTitle?.trim().orEmpty()
                            if (albumName.isNotEmpty()) {
                                if (isNotEmpty()) append(" · ")
                                append(albumName)
                            }
                        }.ifBlank { stringResource(R.string.bm_search_scope_songs) }
                        Text(
                            text = sub,
                            style = AmTheme.typography.caption1,
                            color = colors.labelSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (isCurrent) {
                        AmNowPlayingEqualizerBars(isPlaying = isPlaying)
                    }
                }
                AmTrackMoreButton(
                    tint = colors.labelSecondary,
                    anchorId = "search_song_more_${song.id}",
                    testTag = "search_song_more_${song.id}",
                    contentDescription = moreActionsLabel,
                    onClickLabel = moreActionsLabel,
                    onOpenMenu = openSongMenu,
                )
            }
        }
        if (index < songs.lastIndex) {
            AmHairlineDivider(startIndent = 76.dp)
        }
    }
}

internal fun LazyListScope.pluginSearchPodcastEpisodeItems(
    episodes: List<Song>,
    keyPrefix: String,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onTapEpisode: (Song) -> Unit,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
    onDismissKeyboard: () -> Unit,
) {
    itemsIndexed(
        items = episodes,
        key = { idx, ep -> "${keyPrefix}_${idx}_${ep.id}" },
        contentType = { _, _ -> "search_podcast_episode_row" },
    ) { index, episode ->
        val colors = AmTheme.colors
        val rowContext = LocalContext.current
        val contextMenu = LocalAmContextMenuState.current
        val playlistActions = LocalPlaylistActions.current
        val songActions = LocalSongActions.current
        val isCurrent = episode.id == currentPlayingSongId
        val openEpisodeMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
            contextMenu?.showSongMenu(
                song = episode,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = anchorBounds,
                onPlayNext = onPlayNextSong,
                onPlayLater = onPlayLaterSong,
                showQueueActions = true,
                onToggleStar = songActions::toggleStar,
                onAddToPlaylist = { target ->
                    onDismissKeyboard()
                    playlistActions.add(listOf(target))
                },
                onGoToAlbum = songActions::goToAlbum,
                onGoToPodcast = songActions::goToPodcast,
                onGoToArtists = songActions::goToArtists,
                onShowMediaInfo = songActions::showMediaInfo,
                onRateSong = songActions.rateSongCallbackFor(episode),
            )
        }
        TrackSwipeActionRow(
            itemKey = "${keyPrefix}_${index}_${episode.id}",
            song = episode,
            onPlayNext = { onPlayNextSong(episode) },
            onPlayLater = { onPlayLaterSong(episode) },
            onAddToPlaylist = {
                onDismissKeyboard()
                playlistActions.add(listOf(episode))
            },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.bgCanvas)
                    .weiloTrackRowPressFeedback()
                    .amContextMenuAnchorTrigger(
                        onTap = { onTapEpisode(episode) },
                        onOpenMenu = openEpisodeMenu,
                    )
                    .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AmCoverArtwork(
                    request = SubsonicCoverRequest.from(episode, CoverArtTier.THUMBNAIL_240),
                    contentDescription = episode.title,
                    shape = AmShapes.ArtworkThumb,
                    modifier = Modifier.size(46.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = episode.title,
                        style = AmTheme.typography.body.copy(
                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (isCurrent) colors.brandText else colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = formatEpisodeMetaLine(
                        episode = episode,
                        includePodcastTitle = true,
                        context = rowContext,
                    ).ifBlank {
                        episode.displayArtist.ifBlank { stringResource(R.string.bm_podcast_episode_fallback) }
                    }
                    Text(
                        text = meta,
                        style = AmTheme.typography.caption1,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isCurrent) {
                    AmNowPlayingEqualizerBars(isPlaying = isPlaying)
                }
                AmTrackMoreButton(
                    tint = colors.labelTertiary,
                    onOpenMenu = openEpisodeMenu,
                )
            }
        }
        if (index < episodes.lastIndex) {
            AmHairlineDivider(startIndent = 78.dp)
        }
    }
}

internal fun LazyListScope.pluginSearchAlbumItems(
    albums: List<Album>,
    keyPrefix: String,
    onOpenAlbum: (Album) -> Unit,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onDismissKeyboard: () -> Unit,
) {
    itemsIndexed(
        items = albums,
        key = { idx, al -> "${keyPrefix}_${idx}_${al.id}" },
        contentType = { _, _ -> "search_album_row" },
    ) { index, album ->
        val colors = AmTheme.colors
        val contextMenu = LocalAmContextMenuState.current
        val playlistActions = LocalPlaylistActions.current
        val songActions = LocalSongActions.current
        val sourceKey = "${keyPrefix}_${index}_${album.id}"
        val coverCoordsRef = remember(sourceKey) { arrayOfNulls<LayoutCoordinates>(1) }
        val anticipationState = rememberLiquidMenuPressAnticipationState()
        Row(
            modifier = Modifier.fillMaxWidth().weiloTrackRowPressFeedback()
                .automationTarget("search.result.item", AutomationTargetType.BUTTON, label = album.title, dataId = album.id, entryId = sourceKey, onClick = { onOpenAlbum(album) })
                .amContextMenuAnchorTrigger(
                    onTap = { onOpenAlbum(album) },
                    anchorId = sourceKey,
                    anticipationState = anticipationState,
                    onOpenMenu = { anchorY, anchorBounds ->
                        val triggerBounds = captureEntityPreviewTriggerBounds(
                            anchorY, anchorBounds, coverCoordsRef[0], anticipationState, squareFallbackFromTop = false,
                        )
                        contextMenu?.showAlbumMenu(
                            album = album,
                            anchorYFraction = triggerBounds.anchorY,
                            anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                            anchorId = sourceKey,
                            previewCard = triggerBounds.toPreviewCard(
                                title = album.title,
                                subtitle = album.displayArtist,
                                coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.THUMBNAIL_240),
                                sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                onPreviewClick = { _ -> onOpenAlbum(album); false },
                            ),
                            onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                            onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                            onOpenDetail = onOpenAlbum,
                            onToggleFavorite = songActions::toggleStarAlbum,
                            onAddToPlaylist = { target -> onDismissKeyboard(); playlistActions.addAlbum(target) },
                            onGoToArtists = songActions::goToArtists,
                        )
                    },
                )
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AmCoverArtwork(
                request = SubsonicCoverRequest.from(album, CoverArtTier.THUMBNAIL_240),
                contentDescription = album.title,
                shape = AmShapes.ArtworkThumb,
                modifier = Modifier
                    .size(46.dp)
                    .onPlaced { coords -> if (coords.isAttached) coverCoordsRef[0] = coords }
                    .liquidMenuPressAnticipation(anticipationState, AmShapes.ArtworkThumb, colors.isDark),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = album.title,
                    style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.bm_search_album_subtitle, album.displayArtist),
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (index < albums.lastIndex) {
            AmHairlineDivider(startIndent = 78.dp)
        }
    }
}

internal fun LazyListScope.pluginSearchArtistItems(
    artists: List<Artist>,
    keyPrefix: String,
    onOpenArtist: (Artist) -> Unit,
) {
    itemsIndexed(
        items = artists,
        key = { idx, a -> "${keyPrefix}_${idx}_${a.id}" },
        contentType = { _, _ -> "search_artist_row" },
    ) { index, artist ->
        val colors = AmTheme.colors
        val mochiCardRegistry = LocalMochiCardExpandRegistry.current
        val parentRoute = LocalMochiCardExpandParentRoute.current
        val artistRowInteraction = remember { MutableInteractionSource() }
        val artistExpandKey = remember(artist.serverId, artist.id) { MochiCardExpandKey.ArtistRow(artist.serverId, artist.id) }
        val artistSourceId = "${keyPrefix}_${index}_${artist.id}"
        Row(
            modifier = Modifier.fillMaxWidth()
                .automationTarget("search.result.item", AutomationTargetType.BUTTON, label = artist.name, dataId = artist.id, entryId = artistSourceId, onClick = { mochiCardRegistry?.selectSourceForNextTransition(artistExpandKey, parentRoute, artistSourceId); onOpenArtist(artist) })
                .mochiCardExpandSource(artistExpandKey, artistSourceId, 14.dp, colors.bgCanvas)
                .weiloTrackRowPressFeedback(interactionSource = artistRowInteraction)
                .clickable(interactionSource = artistRowInteraction, indication = null) { mochiCardRegistry?.selectSourceForNextTransition(artistExpandKey, parentRoute, artistSourceId); onOpenArtist(artist) }
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ArtistAvatarArtwork(
                artist = artist, tier = CoverArtTier.THUMBNAIL_240, contentDescription = artist.name,
                shape = CircleShape, modifier = Modifier.size(44.dp),
                placeholderContent = { Text(text = artist.name.take(1).uppercase(), style = AmTheme.typography.headline, color = colors.brandText) },
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(text = artist.name, style = AmTheme.typography.body, color = colors.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = if (artist.albumCount > 0) pluralStringResource(R.plurals.bm_search_artist_albums_subtitle_plural, artist.albumCount, artist.albumCount) else stringResource(R.string.bm_artist),
                    style = AmTheme.typography.caption1, color = colors.labelSecondary)
            }
        }
        if (index < artists.lastIndex) { AmHairlineDivider(startIndent = 76.dp) }
    }
}

internal fun LazyListScope.pluginSearchPlaylistItems(
    playlists: List<Playlist>,
    keyPrefix: String,
    onOpenPlaylist: (Playlist) -> Unit,
) {
    itemsIndexed(
        items = playlists,
        key = { idx, pl -> "${keyPrefix}_${idx}_${pl.id}" },
        contentType = { _, _ -> "search_playlist_row" },
    ) { index, playlist ->
        val colors = AmTheme.colors
        val rowContext = LocalContext.current
        val mochiCardRegistry = LocalMochiCardExpandRegistry.current
        val parentRoute = LocalMochiCardExpandParentRoute.current
        val playlistRowInteraction = remember { MutableInteractionSource() }
        val expandKey = remember(playlist.serverId, playlist.id) { MochiCardExpandKey.PlaylistRow(playlist.serverId, playlist.id) }
        val sourceKey = remember(keyPrefix, index, playlist.id) { "${keyPrefix}_${index}_${playlist.id}" }
        Row(
            modifier = Modifier.fillMaxWidth()
                .automationTarget("search.result.item", AutomationTargetType.BUTTON, label = playlist.name, dataId = playlist.id, entryId = sourceKey, onClick = { mochiCardRegistry?.selectSourceForNextTransition(expandKey, parentRoute, sourceKey); onOpenPlaylist(playlist) })
                .mochiCardExpandSource(expandKey, sourceKey, 14.dp, colors.bgCanvas)
                .weiloTrackRowPressFeedback(interactionSource = playlistRowInteraction)
                .clickable(interactionSource = playlistRowInteraction, indication = null) { mochiCardRegistry?.selectSourceForNextTransition(expandKey, parentRoute, sourceKey); onOpenPlaylist(playlist) }
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PlaylistCoverArtwork(
                playlist = playlist, tier = CoverArtTier.THUMBNAIL_240, contentDescription = playlist.name,
                cornerRadius = AmArtworkRadii.ListThumbDp.dp,
                onPainterLoaded = { painter -> mochiCardRegistry?.updateCoverPainter(expandKey, painter) },
                modifier = Modifier
                    .size(46.dp)
                    .mochiCardExpandSharedSource(expandKey, sourceKey, MochiCardExpandSharedSlot.COVER, AmArtworkRadii.ListThumbDp.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(text = playlist.name, style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium), color = colors.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(text = HomeShelfItem.formatPlaylistShelfSubtitle(playlist, context = rowContext), style = AmTheme.typography.caption1, color = colors.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Image(
                painter = rememberVectorPainter(AmIcons.ChevronRight), contentDescription = null,
                colorFilter = ColorFilter.tint(colors.labelTertiary), modifier = Modifier.size(14.dp),
            )
        }
        if (index < playlists.lastIndex) { AmHairlineDivider(startIndent = 78.dp) }
    }
}

internal fun LazyListScope.pluginSearchPodcastItems(
    podcasts: List<Podcast>,
    keyPrefix: String,
    onOpenPodcast: (Podcast) -> Unit,
    onPlayPodcastLatest: (Podcast) -> Unit,
    canToggleSubscribePodcast: (Podcast) -> Boolean,
    isPodcastSubscribed: (Podcast) -> Boolean,
    onToggleSubscribePodcast: ((Podcast) -> Unit)?,
    onBeforeOpenPodcast: ((Podcast) -> Unit)? = null,
) {
    itemsIndexed(
        items = podcasts,
        key = { idx, pc -> "${keyPrefix}_${idx}_${pc.id}" },
        contentType = { _, _ -> "search_podcast_row" },
    ) { index, podcast ->
        val colors = AmTheme.colors
        val rowContext = LocalContext.current
        val contextMenu = LocalAmContextMenuState.current
        val appMenuBackdrop = LocalLiquidBackdrop.current
        val zoomController = LocalAlbumZoomController.current
        val openPodcastWithZoom = LocalAlbumZoomPodcastOpener.current
        val sourceKey = "${keyPrefix}_${index}_${podcast.id}"
        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
        val anticipationState = rememberLiquidMenuPressAnticipationState()
        val openPodcastRow: (Podcast) -> Unit = { target ->
            val anchor = boundsRef.toAnchor(sourceKey = sourceKey, cornerRadiusDp = AmArtworkRadii.ListThumbDp)
            if (openPodcastWithZoom != null && anchor != null) {
                onBeforeOpenPodcast?.invoke(target)
                openPodcastWithZoom(target, anchor)
            } else {
                onOpenPodcast(target)
            }
        }
        val openPodcastFromPreview: (Rect) -> Boolean = { liveArtworkBounds ->
            val anchor = boundsRef.toAnchor(sourceKey = sourceKey, cornerRadiusDp = AmArtworkRadii.ListThumbDp)
                ?.withFloatingPreviewOpening(liveArtworkBounds, AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP)
            if (openPodcastWithZoom != null && anchor != null) {
                onBeforeOpenPodcast?.invoke(podcast)
                openPodcastWithZoom(podcast, anchor)
                true
            } else {
                onOpenPodcast(podcast)
                false
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().weiloTrackRowPressFeedback()
                .automationTarget("search.result.item", AutomationTargetType.BUTTON, label = podcast.title, dataId = podcast.id, entryId = sourceKey, onClick = { onOpenPodcast(podcast) })
                .amContextMenuAnchorTrigger(
                    onTap = { openPodcastRow(podcast) },
                    anchorId = sourceKey,
                    anticipationState = anticipationState,
                    onOpenMenu = { anchorY, anchorBounds ->
                        val triggerBounds = captureEntityPreviewTriggerBounds(
                            anchorY, anchorBounds, boundsRef, anticipationState, squareFallbackFromTop = false,
                        )
                        contextMenu?.showPodcastMenu(
                            podcast = podcast,
                            anchorYFraction = triggerBounds.anchorY,
                            anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                            anchorId = sourceKey,
                            isDarkSurface = colors.isDark,
                            backdrop = appMenuBackdrop,
                            accentColor = colors.brandPrimary,
                            previewCard = triggerBounds.toPreviewCard(
                                title = podcast.title,
                                subtitle = formatPodcastCompactMeta(podcast, context = rowContext),
                                coverRequest = SubsonicCoverRequest.fromPodcast(podcast, CoverArtTier.THUMBNAIL_240),
                                sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                onPreviewClick = openPodcastFromPreview,
                            ),
                            onPlayLatest = onPlayPodcastLatest,
                            onOpenDetail = openPodcastRow,
                            canToggleSubscribe = canToggleSubscribePodcast(podcast),
                            isSubscribed = isPodcastSubscribed(podcast),
                            onToggleSubscribe = onToggleSubscribePodcast,
                        )
                    },
                )
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AmCoverArtwork(
                request = SubsonicCoverRequest.fromPodcast(podcast, CoverArtTier.THUMBNAIL_240),
                contentDescription = podcast.title,
                shape = AmShapes.ArtworkThumb,
                onPainterLoaded = { painter -> zoomController?.registerSourceCoverPainter(sourceKey, painter) },
                modifier = Modifier
                    .size(46.dp)
                    .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                    .liquidMenuPressAnticipation(anticipationState, AmShapes.ArtworkThumb, colors.isDark),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = podcast.title,
                    style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formatPodcastSubtitle(podcast, context = rowContext)
                        .ifBlank { stringResource(R.string.bm_podcast_fallback) },
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Image(
                painter = rememberVectorPainter(AmIcons.ChevronRight),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.labelTertiary),
                modifier = Modifier.size(14.dp),
            )
        }
        if (index < podcasts.lastIndex) {
            AmHairlineDivider(startIndent = 78.dp)
        }
    }
}
