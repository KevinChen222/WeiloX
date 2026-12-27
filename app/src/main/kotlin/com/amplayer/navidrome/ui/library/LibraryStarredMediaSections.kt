package com.amplayer.navidrome.ui.library

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.LibraryGridAlbumCard
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import com.amplayer.navidrome.ui.common.PluginAndPodcastIcons
import com.amplayer.navidrome.ui.common.toPreviewCard
import com.amplayer.navidrome.ui.formatLibraryGridAlbumSubtitle
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandParentRoute
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.MochiCardExpandKey
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSource
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginPaginatedSlice
import com.amplayer.navidrome.ui.plugin.PodcastGridCard
import com.amplayer.navidrome.ui.showAlbumMenu
import com.amplayer.navidrome.ui.showFavoriteArtistMenu
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

internal fun LazyGridScope.starredAlbumsGridItems(
    albums: ImmutableList<Album>,
    pluginSlice: PluginPaginatedSlice<Album>?,
    actions: StarredLibraryActions,
    onRetry: (() -> Unit)?,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)?,
    ctx: StarredGridRenderContext,
) {
    if (starredSliceEmptyOrErrorOrLoading(
            isEmpty = albums.isEmpty(),
            pluginSlice = pluginSlice,
            loadingKey = "favorites_loading_albums",
            errorKey = "favorites_error_albums",
            emptyKey = "favorites_empty_albums",
            emptyTitleRes = R.string.favorites_empty_albums_title,
            emptyMessageRes = R.string.favorites_empty_albums_message,
            emptyIcon = WeiloMochiIcons.Star,
            onRetry = onRetry,
            onOpenPluginAuth = onOpenPluginAuth,
        )
    ) return

    gridItems(
        items = albums,
        key = { album -> "fav_album_${album.id}" },
        contentType = { "favorite_album_card" },
    ) { album ->
        val colors = AmTheme.colors
        val sourceKey = "library_favorites_album_${album.id}"
        LibraryGridAlbumCard(
            album = album,
            sourceKey = sourceKey,
            onOpenAlbum = actions.onOpenAlbum,
            onOpenAlbumWithAnchor = actions.onOpenAlbumWithAnchor,
            deferColdLoad = ctx.isNavTransitioning,
            onLongPress = { triggerBounds, openDetail, openFromPreview ->
                ctx.contextMenu?.showAlbumMenu(
                    album = album,
                    anchorYFraction = triggerBounds.anchorY,
                    anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                    anchorId = sourceKey,
                    isDarkSurface = colors.isDark,
                    backdrop = ctx.appMenuBackdrop,
                    accentColor = colors.brandPrimary,
                    previewCard = triggerBounds.toPreviewCard(
                        title = album.title,
                        subtitle = formatLibraryGridAlbumSubtitle(album),
                        coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                        sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                        onPreviewClick = openFromPreview,
                    ),
                    onAddToPlaylist = ctx.playlistActions::addAlbum,
                    onPlayNext = { actions.onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                    onPlayLater = { actions.onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                    onOpenDetail = openDetail,
                    onToggleFavorite = actions.onToggleFavoriteAlbum,
                    onGoToArtists = ctx.songActions::goToArtists,
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
        )
    }
    starredAppendLoadingItem(
        key = "favorites_albums_append_loading",
        visible = pluginSlice?.isLoading == true,
    )
}

internal fun LazyGridScope.starredArtistsGridItems(
    artists: ImmutableList<Artist>,
    pluginSlice: PluginPaginatedSlice<Artist>?,
    actions: StarredLibraryActions,
    onRetry: (() -> Unit)?,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)?,
    ctx: StarredGridRenderContext,
) {
    if (starredSliceEmptyOrErrorOrLoading(
            isEmpty = artists.isEmpty(),
            pluginSlice = pluginSlice,
            loadingKey = "favorites_loading_artists",
            errorKey = "favorites_error_artists",
            emptyKey = "favorites_empty_artists",
            emptyTitleRes = R.string.favorites_empty_artists_title,
            emptyMessageRes = R.string.favorites_empty_artists_message,
            emptyIcon = WeiloMochiIcons.Star,
            onRetry = onRetry,
            onOpenPluginAuth = onOpenPluginAuth,
        )
    ) return

    gridItemsIndexed(
        items = artists,
        key = { _, artist -> "fav_artist_${artist.id}" },
        span = { _, _ -> GridItemSpan(maxLineSpan) },
        contentType = { _, _ -> "favorite_artist_row" },
    ) { index, artist ->
        val colors = AmTheme.colors
        val mochiCardRegistry = LocalMochiCardExpandRegistry.current
        val parentRoute = LocalMochiCardExpandParentRoute.current
        val artistExpandKey = MochiCardExpandKey.ArtistRow(artist.serverId, artist.id)
        val artistSourceId = "favorite_artist_${artist.id}"
        val openFavoriteArtist = {
            mochiCardRegistry?.selectSourceForNextTransition(artistExpandKey, parentRoute, artistSourceId)
            actions.onOpenArtist(artist)
        }
        val openArtistMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
            ctx.contextMenu?.showFavoriteArtistMenu(
                artist = artist,
                activeTint = colors.brandPrimary,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = anchorBounds,
                isDarkSurface = colors.isDark,
                backdrop = ctx.appMenuBackdrop,
                openLabel = ctx.openArtistLabel,
                unstarLabel = ctx.unstarLabel,
                starLabel = ctx.starLabel,
                onOpenArtist = { openFavoriteArtist() },
                onToggleFavorite = actions.onToggleFavoriteArtist,
            )
        }
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .mochiCardExpandSource(
                        key = artistExpandKey,
                        sourceId = artistSourceId,
                        cornerRadius = 14.dp,
                        containerColor = colors.bgCanvas,
                    )
                    .testTag("favorite_artist_row_${artist.id}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(AmHardwareShapes.ListThumb)
                        .weiloTrackRowPressFeedback(shape = AmHardwareShapes.ListThumb)
                        .amContextMenuAnchorTrigger(
                            onTap = openFavoriteArtist,
                            onOpenMenu = openArtistMenu,
                        )
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ArtistAvatarArtwork(
                        artist = artist,
                        tier = CoverArtTier.THUMBNAIL_240,
                        contentDescription = artist.name,
                        shape = CircleShape,
                        deferColdLoad = ctx.isNavTransitioning,
                        modifier = Modifier.size(46.dp),
                        placeholderContent = {
                            BasicText(
                                text = artist.name.take(1).uppercase(),
                                style = ctx.monogramStyle,
                            )
                        },
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        BasicText(
                            text = artist.name,
                            style = ctx.artistNameStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (artist.albumCount > 0) {
                            BasicText(
                                text = pluralStringResource(R.plurals.favorites_albums_count_plural, artist.albumCount, artist.albumCount),
                                style = ctx.artistCountStyle,
                                maxLines = 1,
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .testTag("favorite_artist_star_${artist.id}")
                        .semantics {
                            role = Role.Button
                            contentDescription = ctx.unstarLabel
                        }
                        .clickable {
                            ctx.haptics.tick()
                            actions.onToggleFavoriteArtist(artist)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = rememberVectorPainter(ctx.filledStarIcon),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.brandPrimary),
                        modifier = Modifier.size(16.dp),
                    )
                }
                AmTrackMoreButton(
                    tint = colors.labelSecondary,
                    onOpenMenu = { anchorY, anchorBounds ->
                        ctx.haptics.tick()
                        openArtistMenu(anchorY, anchorBounds)
                    },
                    testTag = "favorite_artist_more_${artist.id}",
                    contentDescription = ctx.moreActionsLabel,
                    onClickLabel = ctx.moreActionsLabel,
                )
            }
            if (index < artists.lastIndex) {
                AmHairlineDivider(startIndent = 58.dp)
            }
        }
    }
    starredAppendLoadingItem(
        key = "favorites_artists_append_loading",
        visible = pluginSlice?.isLoading == true,
    )
}

internal fun LazyGridScope.starredPodcastsGridItems(
    pluginSlice: PluginPaginatedSlice<Podcast>?,
    pluginActions: StarredPluginActions?,
    isNavTransitioning: Boolean,
) {
    val podcasts = pluginSlice?.items ?: persistentListOf()
    if (starredSliceEmptyOrErrorOrLoading(
            isEmpty = podcasts.isEmpty(),
            pluginSlice = pluginSlice,
            loadingKey = "favorites_loading_podcasts",
            errorKey = "favorites_error_podcasts",
            emptyKey = "favorites_empty_podcasts",
            emptyTitleRes = R.string.favorites_empty_podcasts_title,
            emptyMessageRes = R.string.favorites_empty_podcasts_message,
            emptyIcon = PluginAndPodcastIcons.Podcast,
            onRetry = pluginActions?.onRetryPodcasts,
            onOpenPluginAuth = pluginActions?.onOpenPluginAuthWithTab,
        )
    ) return

    gridItems(
        items = podcasts,
        key = { podcast -> "fav_podcast_${podcast.id}" },
        contentType = { "favorite_podcast_card" },
    ) { podcast ->
        PodcastGridCard(
            podcast = podcast,
            sourceKey = "library_favorites_podcast_${podcast.id}",
            onOpenPodcast = pluginActions?.onOpenPodcast ?: {},
            onPlayPodcastLatest = pluginActions?.onPlayPodcastLatest ?: {},
            canToggleSubscribe = pluginActions?.canToggleSubscribePodcast?.invoke(podcast) == true,
            isSubscribed = pluginActions?.isPodcastSubscribed?.invoke(podcast) ?: podcast.subscribed,
            onToggleSubscribe = pluginActions?.onToggleSubscribePodcast,
            deferColdLoad = isNavTransitioning,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
        )
    }
    starredAppendLoadingItem(
        key = "favorites_podcasts_append_loading",
        visible = pluginSlice?.isLoading == true,
    )
}
