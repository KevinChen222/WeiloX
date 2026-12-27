package com.amplayer.navidrome.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.LibraryGridAlbumCard
import com.amplayer.navidrome.ui.LibraryGridAlbumCardPlaceholder
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.common.toPreviewCard
import com.amplayer.navidrome.ui.formatLibraryGridAlbumSubtitle
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.PodcastGridCard
import com.amplayer.navidrome.ui.safeGet
import com.amplayer.navidrome.ui.showAlbumMenu
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.Text

internal fun LazyListScope.libraryRootPluginPreviewGridItems(
    colors: AmColors,
    scopedPluginLibrary: PluginLibraryState?,
    supportsPodcasts: Boolean,
    contextMenu: AmContextMenuState?,
    playlistActions: PlaylistActions,
    songActions: SongActions,
    onOpenCategory: (LibraryCategoryKey) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)?,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onOpenPodcast: (Podcast) -> Unit,
    onPlayPodcastLatest: (Podcast) -> Unit,
    canToggleSubscribePodcast: (Podcast) -> Boolean,
    isPodcastSubscribed: (Podcast) -> Boolean,
    onToggleSubscribePodcast: ((Podcast) -> Unit)?,
) {
    val pluginAlbums = scopedPluginLibrary?.savedAlbums ?: persistentListOf()
    val albumsHiddenByPlugin = scopedPluginLibrary?.hiddenLibraryCategories
        ?.any { it.equals("albums", ignoreCase = true) } == true
    val showPluginAlbumsSection = scopedPluginLibrary?.showSignInPrompt != true &&
        !albumsHiddenByPlugin &&
        (scopedPluginLibrary?.capabilities?.supportsUserSavedAlbums == true || pluginAlbums.isNotEmpty())
    val pluginPodcasts = scopedPluginLibrary?.subscribedPodcasts ?: persistentListOf()
    val podcastsHiddenByPlugin = scopedPluginLibrary?.hiddenLibraryCategories
        ?.any { it.equals("podcasts", ignoreCase = true) } == true
    val showPluginPodcastsSection = supportsPodcasts &&
        !podcastsHiddenByPlugin &&
        scopedPluginLibrary?.showSignInPrompt != true &&
        pluginPodcasts.isNotEmpty()

    if (showPluginPodcastsSection) {
        item(key = "library_subscribed_podcasts_title") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(top = 22.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = stringResource(R.string.podcast_subscribed_title),
                    style = AmTheme.typography.title2,
                    color = colors.labelPrimary,
                )
                val seeAllInteraction = remember { MutableInteractionSource() }
                val mochiCardRegistry = LocalMochiCardExpandRegistry.current
                Text(
                    text = stringResource(R.string.bm_see_all),
                    style = AmTheme.typography.subhead,
                    color = colors.brandText,
                    modifier = Modifier
                        .clip(AmHardwareShapes.SearchField)
                        .weiloTrackRowPressFeedback(
                            shape = AmHardwareShapes.SearchField,
                            interactionSource = seeAllInteraction,
                            tint = colors.brandPrimary,
                        )
                        .clickable(
                            interactionSource = seeAllInteraction,
                            indication = null,
                        ) {
                            mochiCardRegistry?.suppressNextExpand()
                            onOpenCategory(LibraryCategoryKey.PODCASTS)
                        }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }
        val podcastRowCount = (pluginPodcasts.take(6).size + 1) / 2
        items(
            count = podcastRowCount,
            key = { rowIndex -> "lib_plugin_pc_row_$rowIndex" },
        ) { rowIndex ->
            val left = pluginPodcasts.getOrNull(rowIndex * 2)
            val right = pluginPodcasts.getOrNull(rowIndex * 2 + 1)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (left != null) {
                    PodcastGridCard(
                        podcast = left,
                        sourceKey = "library_root_podcast_${left.id}",
                        onOpenPodcast = onOpenPodcast,
                        onPlayPodcastLatest = onPlayPodcastLatest,
                        canToggleSubscribe = canToggleSubscribePodcast(left),
                        isSubscribed = isPodcastSubscribed(left),
                        onToggleSubscribe = onToggleSubscribePodcast,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
                if (right != null) {
                    PodcastGridCard(
                        podcast = right,
                        sourceKey = "library_root_podcast_${right.id}",
                        onOpenPodcast = onOpenPodcast,
                        onPlayPodcastLatest = onPlayPodcastLatest,
                        canToggleSubscribe = canToggleSubscribePodcast(right),
                        isSubscribed = isPodcastSubscribed(right),
                        onToggleSubscribe = onToggleSubscribePodcast,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }

    if (showPluginAlbumsSection) {
        item(key = "library_recently_added_title") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(top = 22.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = stringResource(R.string.plugin_library_saved_albums_title),
                    style = AmTheme.typography.title2,
                    color = colors.labelPrimary,
                )
                if (pluginAlbums.isNotEmpty()) {
                    val seeAllInteraction = remember { MutableInteractionSource() }
                    val mochiCardRegistry = LocalMochiCardExpandRegistry.current
                    Text(
                        text = stringResource(R.string.bm_see_all),
                        style = AmTheme.typography.subhead,
                        color = colors.brandText,
                        modifier = Modifier
                            .clip(AmHardwareShapes.SearchField)
                            .weiloTrackRowPressFeedback(
                                shape = AmHardwareShapes.SearchField,
                                interactionSource = seeAllInteraction,
                                tint = colors.brandPrimary,
                            )
                            .clickable(
                                interactionSource = seeAllInteraction,
                                indication = null,
                            ) {
                                mochiCardRegistry?.suppressNextExpand()
                                onOpenCategory(LibraryCategoryKey.ALBUMS)
                            }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
        }

        if (scopedPluginLibrary?.isLoadingAlbums == true && pluginAlbums.isEmpty()) {
            item(key = "plugin_library_albums_loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    WeiloMochiActivityIndicator(
                        size = 20.dp,
                        color = colors.brandPrimary,
                    )
                }
            }
        }

        val pluginRowCount = (pluginAlbums.size + 1) / 2
        items(
            count = pluginRowCount,
            key = { rowIndex -> "lib_plugin_al_row_$rowIndex" },
        ) { rowIndex ->
            val left = pluginAlbums.getOrNull(rowIndex * 2)
            val right = pluginAlbums.getOrNull(rowIndex * 2 + 1)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (left != null) {
                    val leftSourceKey = "library_root_plugin_${left.id}"
                    LibraryGridAlbumCard(
                        album = left,
                        sourceKey = leftSourceKey,
                        onOpenAlbum = onOpenAlbum,
                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                        onLongPress = { triggerBounds, openDetail, openFromPreview ->
                            contextMenu?.showAlbumMenu(
                                album = left,
                                anchorYFraction = triggerBounds.anchorY,
                                anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                                anchorId = leftSourceKey,
                                previewCard = triggerBounds.toPreviewCard(
                                    title = left.title,
                                    subtitle = formatLibraryGridAlbumSubtitle(left),
                                    coverRequest = SubsonicCoverRequest.from(left, CoverArtTier.GRID_400),
                                    sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                    onPreviewClick = openFromPreview,
                                ),
                                onAddToPlaylist = playlistActions::addAlbum,
                                onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                onOpenDetail = openDetail,
                                onToggleFavorite = songActions::toggleStarAlbum,
                                onGoToArtists = onGoToArtists,
                            )
                        },
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
                if (right != null) {
                    val rightSourceKey = "library_root_plugin_${right.id}"
                    LibraryGridAlbumCard(
                        album = right,
                        sourceKey = rightSourceKey,
                        onOpenAlbum = onOpenAlbum,
                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                        onLongPress = { triggerBounds, openDetail, openFromPreview ->
                            contextMenu?.showAlbumMenu(
                                album = right,
                                anchorYFraction = triggerBounds.anchorY,
                                anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                                anchorId = rightSourceKey,
                                previewCard = triggerBounds.toPreviewCard(
                                    title = right.title,
                                    subtitle = formatLibraryGridAlbumSubtitle(right),
                                    coverRequest = SubsonicCoverRequest.from(right, CoverArtTier.GRID_400),
                                    sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                    onPreviewClick = openFromPreview,
                                ),
                                onAddToPlaylist = playlistActions::addAlbum,
                                onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                onOpenDetail = openDetail,
                                onToggleFavorite = songActions::toggleStarAlbum,
                                onGoToArtists = onGoToArtists,
                            )
                        },
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

internal fun LazyListScope.libraryRootCatalogRecentlyAddedGridItems(
    colors: AmColors,
    pagedAlbums: LazyPagingItems<Album>?,
    contextMenu: AmContextMenuState?,
    playlistActions: PlaylistActions,
    songActions: SongActions,
    onOpenCategory: (LibraryCategoryKey) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)?,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
) {
    item(key = "library_recently_added_title") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(top = 22.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = stringResource(R.string.bm_library_recently_added),
                style = AmTheme.typography.title2,
                color = colors.labelPrimary,
            )
            if ((pagedAlbums?.itemCount ?: 0) > 0) {
                val seeAllInteraction = remember { MutableInteractionSource() }
                val mochiCardRegistry = LocalMochiCardExpandRegistry.current
                Text(
                    text = stringResource(R.string.bm_see_all),
                    style = AmTheme.typography.subhead,
                    color = colors.brandText,
                    modifier = Modifier
                        .clip(AmHardwareShapes.SearchField)
                        .weiloTrackRowPressFeedback(
                            shape = AmHardwareShapes.SearchField,
                            interactionSource = seeAllInteraction,
                            tint = colors.brandPrimary,
                        )
                        .clickable(
                            interactionSource = seeAllInteraction,
                            indication = null,
                        ) {
                            mochiCardRegistry?.suppressNextExpand()
                            onOpenCategory(LibraryCategoryKey.ALBUMS)
                        }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }
    }

    val albumCount = pagedAlbums?.itemCount ?: 0
    val rowCount = (albumCount + 1) / 2
    items(
        count = rowCount,
        key = { rowIndex -> "lib_al_row_$rowIndex" },
    ) { rowIndex ->
        val left = pagedAlbums?.safeGet(rowIndex * 2)
        val right = pagedAlbums?.safeGet(rowIndex * 2 + 1)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (left != null) {
                val leftSourceKey = "library_root_recent_${left.id}"
                LibraryGridAlbumCard(
                    album = left,
                    sourceKey = leftSourceKey,
                    onOpenAlbum = onOpenAlbum,
                    onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                    onLongPress = { triggerBounds, openDetail, openFromPreview ->
                        contextMenu?.showAlbumMenu(
                            album = left,
                            anchorYFraction = triggerBounds.anchorY,
                            anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                            anchorId = leftSourceKey,
                            previewCard = triggerBounds.toPreviewCard(
                                title = left.title,
                                subtitle = formatLibraryGridAlbumSubtitle(left),
                                coverRequest = SubsonicCoverRequest.from(left, CoverArtTier.GRID_400),
                                sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                onPreviewClick = openFromPreview,
                            ),
                            onAddToPlaylist = playlistActions::addAlbum,
                            onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                            onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                            onOpenDetail = openDetail,
                            onToggleFavorite = songActions::toggleStarAlbum,
                            onGoToArtists = onGoToArtists,
                        )
                    },
                    modifier = Modifier.weight(1f),
                )
            } else {
                LibraryGridAlbumCardPlaceholder(modifier = Modifier.weight(1f))
            }
            if (right != null) {
                val rightSourceKey = "library_root_recent_${right.id}"
                LibraryGridAlbumCard(
                    album = right,
                    sourceKey = rightSourceKey,
                    onOpenAlbum = onOpenAlbum,
                    onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                    onLongPress = { triggerBounds, openDetail, openFromPreview ->
                        contextMenu?.showAlbumMenu(
                            album = right,
                            anchorYFraction = triggerBounds.anchorY,
                            anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                            anchorId = rightSourceKey,
                            previewCard = triggerBounds.toPreviewCard(
                                title = right.title,
                                subtitle = formatLibraryGridAlbumSubtitle(right),
                                coverRequest = SubsonicCoverRequest.from(right, CoverArtTier.GRID_400),
                                sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                onPreviewClick = openFromPreview,
                            ),
                            onAddToPlaylist = playlistActions::addAlbum,
                            onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                            onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                            onOpenDetail = openDetail,
                            onToggleFavorite = songActions::toggleStarAlbum,
                            onGoToArtists = onGoToArtists,
                        )
                    },
                    modifier = Modifier.weight(1f),
                )
            } else if (rowIndex * 2 + 1 < albumCount) {
                LibraryGridAlbumCardPlaceholder(modifier = Modifier.weight(1f))
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}
