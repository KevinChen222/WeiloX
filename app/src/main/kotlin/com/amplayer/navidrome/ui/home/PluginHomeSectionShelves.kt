package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuPreviewScrimAlpha
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.rememberQuantizedBlurEffectPool
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.HomeCarouselCardLayoutMetrics
import com.amplayer.navidrome.ui.HomeSectionSpec
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.common.fromPodcast
import com.amplayer.navidrome.ui.common.podcast
import com.amplayer.navidrome.ui.common.resolveCachedPlaylistCoverPainter
import com.amplayer.navidrome.ui.common.resolvePlaylistCoverSignature
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AnchorCardKey
import com.amplayer.navidrome.ui.navigation.HERO_EDITORIAL_BLUR_DOWNSCALE
import com.amplayer.navidrome.ui.navigation.HERO_EDITORIAL_BLUR_RADIUS_DP
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomPodcastOpener
import com.amplayer.navidrome.ui.navigation.LocalAnchorCardRegistry
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.anchorCardSource
import com.amplayer.navidrome.ui.navigation.withFloatingPreviewOpening
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginUiError
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import com.amplayer.navidrome.ui.showAlbumMenu
import com.amplayer.navidrome.ui.showSongMenu
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.elastic.MochiPressDefaults
import ui.feice.mochi.effect.overscroll.mochiContainedScroll
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect

@Composable
internal fun ListenNowHeroCarouselSection(
    heroListState: LazyListState,
    displayedHeroItems: ImmutableList<HomeShelfItem>,
    dailyRecommendationsHeroCard: (@Composable (bottomBlurEffect: RenderEffect?, placeholderIcon: ImageVector) -> Unit)?,
    hoistedMusicalNotes: ImageVector,
    contextMenu: AmContextMenuState?,
    playlistActions: PlaylistActions,
    songActions: SongActions,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)?,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onPlayPlaylistQuick: (Playlist) -> Unit,
    openPlaylistMenu: (
        Playlist,
        String,
        String,
        Float,
        Rect,
        Rect,
        CoverArtTier,
        Float,
        (@Composable BoxScope.(Painter?, () -> Float, () -> Float) -> Unit)?,
    ) -> Unit,
    onOpenPodcast: (Podcast) -> Unit,
    onPlayPodcastLatest: (Podcast) -> Unit,
    openPodcastMenu: (
        Podcast,
        String,
        String,
        Float,
        Rect,
        Rect,
        CoverArtTier,
        Float,
        (Podcast) -> Unit,
        (Rect) -> Boolean,
        (@Composable BoxScope.(Painter?, () -> Float, () -> Float) -> Unit)?,
    ) -> Unit,
    onPlaySong: (Song) -> Unit,
    onPlayPodcastEpisode: (Song) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onOpenGenre: (String) -> Unit = {},
    onPlayArtistRadio: (Artist) -> Unit = {},
) {
    val colors = AmTheme.colors
    val heroDensity = LocalDensity.current
    val heroBlurPool = rememberQuantizedBlurEffectPool(maxEntries = 4, stepPx = 2f)
    val heroBottomBlurEffect = remember(heroBlurPool, heroDensity) {
        heroBlurPool.getOrNullForRadiusPx(
            with(heroDensity) {
                (HERO_EDITORIAL_BLUR_RADIUS_DP * HERO_EDITORIAL_BLUR_DOWNSCALE).toPx()
            },
        )
    }
    val heroRowOverscroll = rememberMochiOverscrollEffect()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.bm_home_featured_for_you),
            style = AmTheme.typography.title2,
            color = colors.labelPrimary,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        LazyRow(
            state = heroListState,
            overscrollEffect = heroRowOverscroll,
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .mochiContainedScroll(heroRowOverscroll)
                .testTag("listen_now_hero_carousel"),
        ) {
            if (dailyRecommendationsHeroCard != null) {
                item(
                    key = "hero_daily_recommendations",
                    contentType = "hero_daily_recommendations",
                ) {
                    dailyRecommendationsHeroCard(heroBottomBlurEffect, hoistedMusicalNotes)
                }
            }
            items(
                items = displayedHeroItems,
                key = { item ->
                    when (item) {
                        is HomeShelfItem.Album -> "hero_${item.album.id}"
                        is HomeShelfItem.Playlist -> "hero_playlist_${item.playlist.id}"
                        is HomeShelfItem.Podcast -> "hero_podcast_${item.podcast.id}"
                        is HomeShelfItem.SongItem -> "hero_song_${item.song.id}"
                        is HomeShelfItem.ArtistItem -> "hero_artist_${item.artist.id}"
                        is HomeShelfItem.GenreItem -> "hero_genre_${item.genre.name}"
                        is HomeShelfItem.ArtistRadioItem -> "hero_radio_${item.artist.id}"
                    }
                },
                contentType = { item ->
                    when (item) {
                        is HomeShelfItem.Album -> "hero_card"
                        is HomeShelfItem.Playlist -> "hero_playlist_card"
                        is HomeShelfItem.Podcast -> "hero_podcast_card"
                        is HomeShelfItem.SongItem -> "hero_song_card"
                        is HomeShelfItem.ArtistItem -> "hero_artist_card"
                        is HomeShelfItem.GenreItem -> "hero_genre_card"
                        is HomeShelfItem.ArtistRadioItem -> "hero_artist_radio_card"
                    }
                },
            ) { item ->
                when (item) {
                    is HomeShelfItem.Album -> {
                        val album = item.album
                        val sourceKey = "listen_now_hero_${album.id}"
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                        val onHeroClick = remember(
                            album,
                            sourceKey,
                            boundsRef,
                            editorialOverlay,
                            onOpenAlbumWithAnchor,
                            onOpenAlbum,
                        ) {
                            {
                                val anchor = boundsRef.toAnchor(
                                    sourceKey = sourceKey,
                                    cornerRadiusDp = AmArtworkRadii.HeroCardDp,
                                    editorialOverlay = editorialOverlay,
                                )
                                if (onOpenAlbumWithAnchor != null && anchor != null) {
                                    onOpenAlbumWithAnchor(album, anchor)
                                } else {
                                    onOpenAlbum(album)
                                }
                            }
                        }
                        val onHeroPlay = remember(album, onPlayAlbumQuick) {
                            { onPlayAlbumQuick(album, AlbumQuickPlayMode.PLAY_NOW) }
                        }
                        val onHeroLongPress: (Float, Rect) -> Unit = remember(
                            album,
                            sourceKey,
                            editorialOverlay,
                            heroBottomBlurEffect,
                            colors.isDark,
                            contextMenu,
                            onPlayAlbumQuick,
                            onOpenAlbum,
                            onOpenAlbumWithAnchor,
                            playlistActions,
                            songActions,
                            boundsRef,
                        ) {
                            { anchorY: Float, anchorBounds: Rect ->
                                val artworkBounds = boundsRef.currentUnclippedBoundsInRoot() ?: anchorBounds
                                contextMenu?.showAlbumMenu(
                                    album = album,
                                    anchorYFraction = anchorY,
                                    anchorBoundsInRoot = anchorBounds,
                                    anchorId = sourceKey,
                                    previewCard = AmContextMenuAlbumPreview(
                                        title = album.title,
                                        subtitle = editorialOverlay.subtitle,
                                        coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.DETAIL_640),
                                        sourceArtworkBoundsInRoot = artworkBounds,
                                        sourceCornerRadiusDp = AmArtworkRadii.HeroCardDp,
                                        openStartPressScale = MochiPressDefaults.Scale,
                                        heroOverlayContent = { painter, _, _ ->
                                            if (painter != null && heroBottomBlurEffect != null) {
                                                HomeHeroAlbumCardBottomBlurBackdrop(
                                                    painter = painter,
                                                    blurEffect = heroBottomBlurEffect,
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            }
                                            HomeHeroAlbumCardEditorialOverlay(
                                                overlay = editorialOverlay,
                                                onPlayClick = null,
                                                hasBlurBackdrop = heroBottomBlurEffect != null && painter != null,
                                                modifier = Modifier.align(Alignment.BottomCenter),
                                            )
                                        },
                                        onPreviewClick = { liveArtworkBounds ->
                                            val anchor = boundsRef.toAnchor(
                                                sourceKey = sourceKey,
                                                cornerRadiusDp = AmArtworkRadii.HeroCardDp,
                                                editorialOverlay = editorialOverlay,
                                            )?.withFloatingPreviewOpening(
                                                liveArtworkBoundsInRoot = liveArtworkBounds,
                                                cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                                                scrimAlpha = resolveAmContextMenuPreviewScrimAlpha(
                                                    isDarkSurface = colors.isDark,
                                                ),
                                            )
                                            if (onOpenAlbumWithAnchor != null && anchor != null) {
                                                onOpenAlbumWithAnchor(album, anchor)
                                                true
                                            } else {
                                                onOpenAlbum(album)
                                                false
                                            }
                                        },
                                    ),
                                    onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                    onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                    onOpenDetail = onOpenAlbum,
                                    onToggleFavorite = songActions::toggleStarAlbum,
                                    onAddToPlaylist = playlistActions::addAlbum,
                                    onGoToArtists = songActions::goToArtists,
                                )
                            }
                        }
                        HomeHeroAlbumCard(
                            album = album,
                            editorialOverlay = editorialOverlay,
                            bottomBlurEffect = heroBottomBlurEffect,
                            placeholderIcon = hoistedMusicalNotes,
                            sourceKey = sourceKey,
                            boundsRef = boundsRef,
                            onClick = onHeroClick,
                            onPlayClick = onHeroPlay,
                            onLongPress = onHeroLongPress,
                        )
                    }

                    is HomeShelfItem.Playlist -> {
                        val playlist = item.playlist
                        val sourceKey = "listen_now_hero_playlist_${playlist.id}"
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                        val onHeroClick = remember(playlist, onOpenPlaylist) {
                            { onOpenPlaylist(playlist) }
                        }
                        val onHeroPlay = remember(playlist, onPlayPlaylistQuick) {
                            { onPlayPlaylistQuick(playlist) }
                        }
                        val onHeroLongPress: (Float, Rect) -> Unit = remember(
                            playlist,
                            sourceKey,
                            editorialOverlay,
                            heroBottomBlurEffect,
                            openPlaylistMenu,
                            boundsRef,
                        ) {
                            { anchorY: Float, anchorBounds: Rect ->
                                val artworkBounds = boundsRef.currentUnclippedBoundsInRoot() ?: anchorBounds
                                openPlaylistMenu(
                                    playlist,
                                    sourceKey,
                                    editorialOverlay.subtitle,
                                    anchorY,
                                    anchorBounds,
                                    artworkBounds,
                                    CoverArtTier.DETAIL_640,
                                    AmArtworkRadii.HeroCardDp,
                                ) { painter, _, _ ->
                                    if (painter != null && heroBottomBlurEffect != null) {
                                        HomeHeroAlbumCardBottomBlurBackdrop(
                                            painter = painter,
                                            blurEffect = heroBottomBlurEffect,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                    HomeHeroAlbumCardEditorialOverlay(
                                        overlay = editorialOverlay,
                                        onPlayClick = null,
                                        hasBlurBackdrop = heroBottomBlurEffect != null && painter != null,
                                        playContentDescription = stringResource(R.string.bm_home_play_playlist_a11y),
                                        modifier = Modifier.align(Alignment.BottomCenter),
                                    )
                                }
                            }
                        }
                        HomeHeroPlaylistCard(
                            playlist = playlist,
                            editorialOverlay = editorialOverlay,
                            bottomBlurEffect = heroBottomBlurEffect,
                            placeholderIcon = hoistedMusicalNotes,
                            sourceKey = sourceKey,
                            boundsRef = boundsRef,
                            onClick = onHeroClick,
                            onPlayClick = onHeroPlay,
                            onLongPress = onHeroLongPress,
                        )
                    }

                    is HomeShelfItem.Podcast -> {
                        val podcast = item.podcast
                        val sourceKey = "listen_now_hero_podcast_${podcast.id}"
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                        val podcastIcon = WeiloMochiIcons.podcast(selected = false)
                        val openPodcastWithZoom = LocalAlbumZoomPodcastOpener.current
                        val openHeroPodcastTile: (Podcast) -> Unit = { target ->
                            val anchor = boundsRef.toAnchor(
                                sourceKey = sourceKey,
                                cornerRadiusDp = AmArtworkRadii.HeroCardDp,
                                editorialOverlay = editorialOverlay,
                            )
                            if (openPodcastWithZoom != null && anchor != null) {
                                openPodcastWithZoom(target, anchor)
                            } else {
                                onOpenPodcast(target)
                            }
                        }
                        val openHeroPodcastFromPreview: (Rect) -> Boolean = { liveArtworkBounds ->
                            val anchor = boundsRef.toAnchor(
                                sourceKey = sourceKey,
                                cornerRadiusDp = AmArtworkRadii.HeroCardDp,
                                editorialOverlay = editorialOverlay,
                            )?.withFloatingPreviewOpening(
                                liveArtworkBoundsInRoot = liveArtworkBounds,
                                cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                                scrimAlpha = resolveAmContextMenuPreviewScrimAlpha(
                                    isDarkSurface = colors.isDark,
                                ),
                            )
                            if (openPodcastWithZoom != null && anchor != null) {
                                openPodcastWithZoom(podcast, anchor)
                                true
                            } else {
                                onOpenPodcast(podcast)
                                false
                            }
                        }
                        HomeHeroGenericArtworkCard(
                            coverRequest = remember(podcast.serverId, podcast.coverArt) {
                                SubsonicCoverRequest.fromPodcast(podcast, CoverArtTier.DETAIL_640)
                            },
                            testTag = "hero_podcast_${podcast.id}",
                            editorialOverlay = editorialOverlay,
                            bottomBlurEffect = heroBottomBlurEffect,
                            placeholderIcon = podcastIcon,
                            sourceKey = sourceKey,
                            boundsRef = boundsRef,
                            playContentDescription = stringResource(R.string.bm_home_play_latest_podcast_a11y),
                            onClick = { openHeroPodcastTile(podcast) },
                            onPlayClick = { onPlayPodcastLatest(podcast) },
                            onLongPress = { anchorY, anchorBounds ->
                                val artworkBounds = boundsRef.currentUnclippedBoundsInRoot() ?: anchorBounds
                                openPodcastMenu(
                                    podcast,
                                    sourceKey,
                                    editorialOverlay.subtitle,
                                    anchorY,
                                    anchorBounds,
                                    artworkBounds,
                                    CoverArtTier.DETAIL_640,
                                    AmArtworkRadii.HeroCardDp,
                                    openHeroPodcastTile,
                                    openHeroPodcastFromPreview,
                                ) { painter, _, _ ->
                                    if (painter != null && heroBottomBlurEffect != null) {
                                        HomeHeroAlbumCardBottomBlurBackdrop(
                                            painter = painter,
                                            blurEffect = heroBottomBlurEffect,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                    HomeHeroAlbumCardEditorialOverlay(
                                        overlay = editorialOverlay,
                                        onPlayClick = null,
                                        hasBlurBackdrop = heroBottomBlurEffect != null && painter != null,
                                        playContentDescription = stringResource(R.string.bm_home_play_latest_podcast_a11y),
                                        modifier = Modifier.align(Alignment.BottomCenter),
                                    )
                                }
                            },
                        )
                    }

                    is HomeShelfItem.SongItem -> {
                        val song = item.song
                        val sourceKey = "listen_now_hero_song_${song.id}"
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                        val triggerPlay = {
                            if (song.isPodcastEpisode) onPlayPodcastEpisode(song) else onPlaySong(song)
                        }
                        HomeHeroGenericArtworkCard(
                            coverRequest = remember(song) {
                                SubsonicCoverRequest.from(song, CoverArtTier.DETAIL_640)
                            },
                            testTag = "hero_song_${song.id}",
                            editorialOverlay = editorialOverlay,
                            bottomBlurEffect = heroBottomBlurEffect,
                            placeholderIcon = hoistedMusicalNotes,
                            sourceKey = sourceKey,
                            boundsRef = boundsRef,
                            playContentDescription = stringResource(R.string.bm_home_play_track_a11y),
                            onClick = triggerPlay,
                            onPlayClick = triggerPlay,
                            onLongPress = { anchorY, anchorBounds ->
                                contextMenu?.showSongMenu(
                                    song = song,
                                    anchorYFraction = anchorY,
                                    anchorBoundsInRoot = anchorBounds,
                                    onPlayNext = songActions::playNext,
                                    onPlayLater = songActions::playLater,
                                    showQueueActions = true,
                                    onToggleStar = songActions::toggleStar,
                                    onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                    onGoToAlbum = songActions::goToAlbum,
                                    onGoToPodcast = songActions::goToPodcast,
                                    onGoToArtists = songActions::goToArtists,
                                    onShowMediaInfo = songActions::showMediaInfo,
                                    onRateSong = songActions.rateSongCallbackFor(song),
                                )
                            },
                        )
                    }

                    is HomeShelfItem.ArtistItem -> {
                        val artist = item.artist
                        val sourceKey = "listen_now_hero_artist_${artist.id}"
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                        HomeHeroGenericArtworkCard(
                            coverRequest = remember(artist) {
                                artist.coverArtId?.takeIf { it.isNotBlank() }?.let { artId ->
                                    SubsonicCoverRequest(artist.serverId, artId, CoverArtTier.DETAIL_640)
                                }
                            },
                            testTag = "hero_artist_${artist.id}",
                            editorialOverlay = editorialOverlay,
                            bottomBlurEffect = heroBottomBlurEffect,
                            placeholderIcon = WeiloMochiIcons.people(selected = false),
                            sourceKey = sourceKey,
                            boundsRef = boundsRef,
                            playContentDescription = stringResource(R.string.bm_home_open_artist_a11y),
                            onClick = { onOpenArtist(artist) },
                            onPlayClick = null,
                            onLongPress = null,
                        )
                    }

                    is HomeShelfItem.GenreItem -> {
                        val genre = item.genre
                        val sourceKey = "listen_now_hero_genre_${genre.name}"
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                        HomeHeroGenericArtworkCard(
                            coverRequest = remember(item.serverId, item.coverArtId) {
                                item.coverArtId?.takeIf { it.isNotBlank() }?.let { artId ->
                                    SubsonicCoverRequest(item.serverId, artId, CoverArtTier.DETAIL_640)
                                }
                            },
                            testTag = "hero_genre_${genre.name}",
                            editorialOverlay = editorialOverlay,
                            bottomBlurEffect = heroBottomBlurEffect,
                            placeholderIcon = hoistedMusicalNotes,
                            sourceKey = sourceKey,
                            boundsRef = boundsRef,
                            playContentDescription = genre.name,
                            onClick = { onOpenGenre(genre.name) },
                            onPlayClick = null,
                            onLongPress = null,
                        )
                    }

                    is HomeShelfItem.ArtistRadioItem -> {
                        val artist = item.artist
                        val sourceKey = "listen_now_hero_radio_${artist.id}"
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                        HomeHeroGenericArtworkCard(
                            coverRequest = remember(artist) {
                                artist.coverArtId?.takeIf { it.isNotBlank() }?.let { artId ->
                                    SubsonicCoverRequest(artist.serverId, artId, CoverArtTier.DETAIL_640)
                                }
                            },
                            testTag = "hero_radio_${artist.id}",
                            editorialOverlay = editorialOverlay,
                            bottomBlurEffect = heroBottomBlurEffect,
                            placeholderIcon = WeiloMochiIcons.people(selected = false),
                            sourceKey = sourceKey,
                            boundsRef = boundsRef,
                            playContentDescription = stringResource(R.string.home_section_artist_radio),
                            onClick = { onPlayArtistRadio(artist) },
                            onPlayClick = { onPlayArtistRadio(artist) },
                            onLongPress = null,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PluginHomeEmptyOrErrorState(
    homeError: PluginUiError?,
    onRefresh: () -> Unit,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    MochiEmptyState(
        title = if (homeError != null) {
            stringResource(R.string.plugin_home_error_title)
        } else {
            stringResource(R.string.plugin_home_empty_title)
        },
        message = homeError?.message ?: stringResource(R.string.plugin_home_empty_body),
        icon = {
            WeiloMochiIcon(
                spec = if (homeError != null) WeiloMochiIcons.AlertCircle else WeiloMochiIcons.ExtensionPuzzle,
                size = 40.dp,
                tint = colors.labelTertiary,
            )
        },
        action = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val remediation = homeError?.remediation
                if (remediation != null && onOpenPluginAuth != null) {
                    val actionLabel = when (remediation) {
                        PluginErrorRemediation.SIGN_IN ->
                            stringResource(R.string.plugin_error_action_sign_in)
                        PluginErrorRemediation.CONFIGURE_VARS ->
                            stringResource(R.string.plugin_error_action_configure)
                    }
                    WeiloMochiButton(
                        onClick = { onOpenPluginAuth(remediation.toInitialAuthTab()) },
                        style = MochiButtonStyle.Filled,
                        modifier = Modifier.testTag("plugin_home_remediate_btn"),
                    ) {
                        Text(
                            text = actionLabel,
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onBrandPrimary,
                        )
                    }
                }
                WeiloMochiButton(
                    onClick = onRefresh,
                    style = MochiButtonStyle.Tonal,
                ) {
                    Text(
                        text = stringResource(R.string.plugin_home_retry),
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.brandText,
                    )
                }
            }
        },
        modifier = modifier
            .padding(top = 48.dp)
            .testTag("plugin_home_empty_state"),
    )
}

@Composable
internal fun HomeShelfPlaylistCard(
    item: HomeShelfItem.Playlist,
    section: HomeSectionSpec,
    cardMetrics: HomeCarouselCardLayoutMetrics,
    cardTitleStyle: TextStyle,
    cardArtistStyle: TextStyle,
    cardPlaceholder: @Composable () -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onPlaylistLongPress: (Playlist, String, String, Float, Rect, Rect) -> Unit,
) {
    val playlist = item.playlist
    val context = LocalContext.current
    val anchorRegistry = LocalAnchorCardRegistry.current
    val customCoverPath = LocalCustomArtworkState.current
        .playlistCoverPath(playlist.serverId, playlist.id)
    val anchorKey = remember(playlist.serverId, playlist.id) {
        AnchorCardKey.Playlist(playlist.serverId, playlist.id)
    }
    val sourceKey = remember(section.testTagPrefix, playlist.id) {
        "${section.testTagPrefix}playlist_${playlist.id}"
    }
    val coverSignature = remember(playlist.serverId, playlist.id, playlist.coverArtId, customCoverPath) {
        resolvePlaylistCoverSignature(playlist, customCoverPath)
    }
    val cachedBridgePainter = remember(context, playlist.serverId, playlist.id, playlist.coverArtId, customCoverPath) {
        resolveCachedPlaylistCoverPainter(
            context = context,
            playlist = playlist,
            customCoverPath = customCoverPath,
            preferredTier = CoverArtTier.GRID_400,
        )
    }
    var loadedPainter by remember(playlist.serverId, playlist.id, playlist.coverArtId, customCoverPath) {
        mutableStateOf<Painter?>(null)
    }
    val effectiveBridgePainter = loadedPainter ?: cachedBridgePainter
    LaunchedEffect(anchorRegistry, anchorKey, sourceKey, effectiveBridgePainter, coverSignature) {
        anchorRegistry?.updateSourceCoverSignature(anchorKey, coverSignature, sourceId = sourceKey)
        anchorRegistry?.updatePainter(anchorKey, effectiveBridgePainter, sourceId = sourceKey)
    }
    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
    val onTapPlaylist = remember(anchorRegistry, anchorKey, sourceKey, playlist, onOpenPlaylist) {
        {
            anchorRegistry?.selectSourceForNextTransition(anchorKey, sourceKey)
            onOpenPlaylist(playlist)
        }
    }
    val onOpenPlaylistCardMenu = remember(
        anchorRegistry,
        anchorKey,
        playlist,
        sourceKey,
        item.subtitle,
        onPlaylistLongPress,
        boundsRef,
    ) {
        { anchorY: Float, anchorBounds: Rect ->
            anchorRegistry?.selectSourceForNextTransition(anchorKey, sourceKey)
            val artworkBounds = boundsRef.currentUnclippedBoundsInRoot()
                ?: Rect(
                    anchorBounds.left,
                    anchorBounds.top,
                    anchorBounds.right,
                    anchorBounds.top + anchorBounds.width,
                )
            onPlaylistLongPress(
                playlist,
                sourceKey,
                item.subtitle,
                anchorY,
                anchorBounds,
                artworkBounds,
            )
        }
    }
    Column(
        modifier = Modifier
            .width(cardMetrics.coverSize)
            .height(cardMetrics.rowHeight)
            .testTag(sourceKey)
            .amContextMenuAnchorTrigger(
                onTap = onTapPlaylist,
                anchorId = sourceKey,
                mergeDescendants = true,
                onOpenMenu = onOpenPlaylistCardMenu,
            ),
        verticalArrangement = Arrangement.spacedBy(cardMetrics.verticalSpacing),
    ) {
        PlaylistCoverArtwork(
            playlist = playlist,
            tier = CoverArtTier.GRID_400,
            contentDescription = null,
            shape = HomeArtworkCardShape,
            onPainterLoaded = { painter ->
                loadedPainter = painter
                anchorRegistry?.updatePainter(anchorKey, painter, sourceId = sourceKey)
            },
            modifier = Modifier
                .size(cardMetrics.coverSize)
                .anchorCardSource(
                    key = anchorKey,
                    cornerRadiusDp = AmArtworkRadii.GridCardDp.dp,
                    isHeroCard = true,
                    hasEditorialBridge = false,
                    sourceId = sourceKey,
                )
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

@Composable
internal fun HomeShelfPodcastCard(
    item: HomeShelfItem.Podcast,
    section: HomeSectionSpec,
    cardMetrics: HomeCarouselCardLayoutMetrics,
    cardTitleStyle: TextStyle,
    cardArtistStyle: TextStyle,
    podcastCardPlaceholder: @Composable () -> Unit,
    onOpenPodcast: (Podcast) -> Unit,
    onPodcastLongPress: (Podcast, String, String, Float, Rect, Rect, (Podcast) -> Unit, (Rect) -> Boolean) -> Unit,
) {
    val podcast = item.podcast
    val zoomController = LocalAlbumZoomController.current
    val openPodcastWithZoom = LocalAlbumZoomPodcastOpener.current
    val sourceKey = remember(section.testTagPrefix, podcast.id) {
        "${section.testTagPrefix}podcast_${podcast.id}"
    }
    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
    val openPodcastTile: (Podcast) -> Unit = { target ->
        val anchor = boundsRef.toAnchor(
            sourceKey = sourceKey,
            cornerRadiusDp = AmArtworkRadii.GridCardDp,
        )
        if (openPodcastWithZoom != null && anchor != null) {
            openPodcastWithZoom(target, anchor)
        } else {
            onOpenPodcast(target)
        }
    }
    val openPodcastFromPreview: (Rect) -> Boolean = { liveArtworkBounds ->
        val anchor = boundsRef.toAnchor(
            sourceKey = sourceKey,
            cornerRadiusDp = AmArtworkRadii.GridCardDp,
        )?.withFloatingPreviewOpening(
            liveArtworkBoundsInRoot = liveArtworkBounds,
            cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
        )
        if (openPodcastWithZoom != null && anchor != null) {
            openPodcastWithZoom(podcast, anchor)
            true
        } else {
            onOpenPodcast(podcast)
            false
        }
    }
    Column(
        modifier = Modifier
            .width(cardMetrics.coverSize)
            .height(cardMetrics.rowHeight)
            .testTag(sourceKey)
            .amContextMenuAnchorTrigger(
                onTap = { openPodcastTile(podcast) },
                anchorId = sourceKey,
                mergeDescendants = true,
                onOpenMenu = { anchorY, anchorBounds ->
                    val artworkBounds = boundsRef.currentUnclippedBoundsInRoot()
                        ?: Rect(
                            anchorBounds.left,
                            anchorBounds.top,
                            anchorBounds.right,
                            anchorBounds.top + anchorBounds.width,
                        )
                    onPodcastLongPress(
                        podcast,
                        sourceKey,
                        item.subtitle,
                        anchorY,
                        anchorBounds,
                        artworkBounds,
                        openPodcastTile,
                        openPodcastFromPreview,
                    )
                },
            ),
        verticalArrangement = Arrangement.spacedBy(cardMetrics.verticalSpacing),
    ) {
        val podcastCoverRequest = remember(podcast.serverId, podcast.coverArt) {
            SubsonicCoverRequest.fromPodcast(podcast, CoverArtTier.GRID_400)
        }
        AmCoverArtwork(
            request = podcastCoverRequest,
            contentDescription = null,
            shape = HomeArtworkCardShape,
            onPainterLoaded = { painter ->
                zoomController?.registerSourceCoverPainter(sourceKey, painter)
            },
            modifier = Modifier
                .size(cardMetrics.coverSize)
                .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                .weiloCardPressFeedback(shape = HomeArtworkCardShape),
            placeholderContent = podcastCardPlaceholder,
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

@Composable
internal fun HomeShelfSongCard(
    item: HomeShelfItem.SongItem,
    section: HomeSectionSpec,
    cardMetrics: HomeCarouselCardLayoutMetrics,
    cardTitleStyle: TextStyle,
    cardArtistStyle: TextStyle,
    cardPlaceholder: @Composable () -> Unit,
    onPlaySong: (Song) -> Unit,
    onSongLongPress: (Song, Float, Rect) -> Unit,
) {
    val song = item.song
    val sourceKey = remember(section.testTagPrefix, song.id) {
        "${section.testTagPrefix}song_${song.id}"
    }
    Column(
        modifier = Modifier
            .width(cardMetrics.coverSize)
            .height(cardMetrics.rowHeight)
            .testTag(sourceKey)
            .amContextMenuAnchorTrigger(
                onTap = { onPlaySong(song) },
                anchorId = sourceKey,
                mergeDescendants = true,
                onOpenMenu = { anchorY, anchorBounds ->
                    onSongLongPress(song, anchorY, anchorBounds)
                },
            ),
        verticalArrangement = Arrangement.spacedBy(cardMetrics.verticalSpacing),
    ) {
        val songCoverRequest = remember(song) {
            SubsonicCoverRequest.from(song, CoverArtTier.GRID_400)
        }
        AmCoverArtwork(
            request = songCoverRequest,
            contentDescription = null,
            shape = HomeArtworkCardShape,
            modifier = Modifier
                .size(cardMetrics.coverSize)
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

@Composable
internal fun HomeShelfArtistCard(
    item: HomeShelfItem.ArtistItem,
    section: HomeSectionSpec,
    cardMetrics: HomeCarouselCardLayoutMetrics,
    cardTitleStyle: TextStyle,
    cardArtistStyle: TextStyle,
    onOpenArtist: (Artist) -> Unit,
) {
    val colors = AmTheme.colors
    val artist = item.artist
    val sourceKey = remember(section.testTagPrefix, artist.id) {
        "${section.testTagPrefix}artist_${artist.id}"
    }
    val cardInteraction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .width(cardMetrics.coverSize)
            .height(cardMetrics.rowHeight)
            .testTag(sourceKey)
            .clickable(
                interactionSource = cardInteraction,
                indication = null,
            ) { onOpenArtist(artist) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(cardMetrics.verticalSpacing),
    ) {
        ArtistAvatarArtwork(
            artist = artist,
            tier = CoverArtTier.GRID_400,
            contentDescription = artist.name,
            shape = CircleShape,
            modifier = Modifier
                .size(cardMetrics.coverSize)
                .weiloCardPressFeedback(shape = CircleShape),
            placeholderContent = {
                Text(
                    text = artist.name.take(1).uppercase(),
                    style = AmTheme.typography.title1,
                    color = colors.brandText,
                )
            },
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
