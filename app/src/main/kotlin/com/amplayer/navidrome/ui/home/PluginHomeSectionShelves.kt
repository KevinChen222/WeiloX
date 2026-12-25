package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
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
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreviewStyle
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuPreviewScrimAlpha
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.rememberQuantizedBlurEffectPool
import com.amplayer.navidrome.core.liquidmenu.computeAnticipationLiftedBounds
import com.amplayer.navidrome.core.liquidmenu.liquidMenuPressAnticipation
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.HomeCarouselCardLayoutMetrics
import com.amplayer.navidrome.ui.HomeCarouselCardSpec
import com.amplayer.navidrome.ui.HomeSectionSpec
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.common.fromPodcast
import com.amplayer.navidrome.ui.common.podcast
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.common.resolveCachedPlaylistCoverPainter
import com.amplayer.navidrome.ui.common.resolvePlaylistCoverSignature
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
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
import com.amplayer.navidrome.ui.showAlbumMenu
import com.amplayer.navidrome.ui.showSongMenu
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.overscroll.mochiContainedScroll
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect

@Composable
internal fun ListenNowHeroCarouselSection(
    heroListState: LazyListState,
    displayedHeroItems: ImmutableList<HomeShelfItem>,
    hoistedMusicalNotes: ImageVector,
    contextMenu: AmContextMenuState?,
    playlistActions: PlaylistActions,
    songActions: SongActions,
    actions: ListenNowActions,
    menuHandlers: ListenNowContextMenuHandlers,
    metrics: HomeResponsiveMetrics = HomeResponsiveMetrics.Reference420,
) {
    val colors = AmTheme.colors
    val typography = AmTheme.typography
    val heroDensity = LocalDensity.current
    val heroBlurPool = rememberQuantizedBlurEffectPool(maxEntries = 4, stepPx = 2f)
    val heroBottomBlurEffect = remember(heroBlurPool, heroDensity) {
        heroBlurPool.getOrNullForRadiusPx(
            with(heroDensity) { (HERO_EDITORIAL_BLUR_RADIUS_DP * HERO_EDITORIAL_BLUR_DOWNSCALE).toPx() },
        )
    }
    val heroHeaderStyle = remember(typography, colors.labelPrimary, metrics.sectionTitleSize, metrics.sectionTitleLineHeight) {
        typography.title2.copy(
            fontSize = metrics.sectionTitleSize,
            lineHeight = metrics.sectionTitleLineHeight,
            fontWeight = FontWeight.Bold,
            color = colors.labelPrimary,
            platformStyle = HomeCarouselCardSpec.TextPlatformStyle,
            lineHeightStyle = HomeCarouselCardSpec.TextLineHeightStyle,
        )
    }
    RegisterAutomationScrollContainer("home.hero", listState = heroListState)
    val heroRowOverscroll = rememberMochiOverscrollEffect()
    Column {
        BasicText(
            text = stringResource(R.string.home_top_picks_title),
            style = heroHeaderStyle,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = metrics.horizontalMargin),
        )
        Spacer(modifier = Modifier.height(metrics.topPicksHeaderToHeroGap))
        LazyRow(
            state = heroListState,
            overscrollEffect = heroRowOverscroll,
            contentPadding = PaddingValues(horizontal = metrics.horizontalMargin),
            horizontalArrangement = Arrangement.spacedBy(metrics.cardGap),
            modifier = Modifier
                .height(metrics.portraitHeight)
                .mochiContainedScroll(heroRowOverscroll)
                .testTag("listen_now_hero_carousel"),
        ) {
            itemsIndexed(
                items = displayedHeroItems,
                key = { _, item ->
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
                contentType = { _, item ->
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
            ) { index, item ->
                val occurrence = index + 1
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
                            actions.onOpenAlbumWithAnchor,
                            actions.onOpenAlbum,
                            metrics.portraitCornerRadiusDp,
                        ) {
                            {
                                val anchor = boundsRef.toAnchor(
                                    sourceKey = sourceKey,
                                    cornerRadiusDp = metrics.portraitCornerRadiusDp,
                                    editorialOverlay = editorialOverlay,
                                )
                                val openWithAnchor = actions.onOpenAlbumWithAnchor
                                if (openWithAnchor != null && anchor != null) {
                                    openWithAnchor(album, anchor)
                                } else {
                                    actions.onOpenAlbum(album)
                                }
                            }
                        }
                        val onHeroLongPress: (Float, Rect, Rect, Float) -> Unit = remember(
                            album,
                            sourceKey,
                            editorialOverlay,
                            heroBottomBlurEffect,
                            colors.isDark,
                            contextMenu,
                            actions.onPlayAlbumQuick,
                            actions.onOpenAlbum,
                            actions.onOpenAlbumWithAnchor,
                            playlistActions,
                            songActions,
                            boundsRef,
                            metrics.portraitCornerRadiusDp,
                            metrics.portraitAspectRatio,
                        ) {
                            { anchorY, restingBounds, liftedBounds, liftedScale ->
                                contextMenu?.showAlbumMenu(
                                    album = album,
                                    anchorYFraction = anchorY,
                                    anchorBoundsInRoot = restingBounds,
                                    anchorId = sourceKey,
                                    previewCard = AmContextMenuAlbumPreview(
                                        title = album.title,
                                        subtitle = editorialOverlay.subtitle,
                                        coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.DETAIL_640),
                                        sourceArtworkBoundsInRoot = restingBounds,
                                        liftedSourceBoundsInRoot = liftedBounds,
                                        sourceCornerRadiusDp = metrics.portraitCornerRadiusDp,
                                        style = AmContextMenuAlbumPreviewStyle.FULL_BLEED_HERO,
                                        artworkAspectRatio = metrics.portraitAspectRatio,
                                        openStartPressScale = liftedScale,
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
                                                showPlayButton = false,
                                                modifier = Modifier.align(Alignment.BottomCenter),
                                            )
                                        },
                                        onPreviewClick = { liveArtworkBounds ->
                                            val anchor = boundsRef.toAnchor(
                                                sourceKey = sourceKey,
                                                cornerRadiusDp = metrics.portraitCornerRadiusDp,
                                                editorialOverlay = editorialOverlay,
                                            )?.withFloatingPreviewOpening(
                                                liveArtworkBoundsInRoot = liveArtworkBounds,
                                                cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                                                scrimAlpha = resolveAmContextMenuPreviewScrimAlpha(colors.isDark),
                                            )
                                            val openWithAnchor = actions.onOpenAlbumWithAnchor
                                            if (openWithAnchor != null && anchor != null) {
                                                openWithAnchor(album, anchor)
                                                true
                                            } else {
                                                actions.onOpenAlbum(album)
                                                false
                                            }
                                        },
                                    ),
                                    onPlayNext = {
                                        actions.onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT)
                                    },
                                    onPlayLater = {
                                        actions.onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER)
                                    },
                                    onOpenDetail = actions.onOpenAlbum,
                                    onToggleFavorite = songActions::toggleStarAlbum,
                                    onShare = songActions::shareAlbum,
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
                            onLongPress = onHeroLongPress,
                            metrics = metrics,
                            occurrence = occurrence,
                        )
                    }

                    is HomeShelfItem.Playlist -> {
                        val playlist = item.playlist
                        val sourceKey = "listen_now_hero_playlist_${playlist.id}"
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                        val onHeroClick = remember(playlist, actions.onOpenPlaylist) { { actions.onOpenPlaylist(playlist) } }
                        val onHeroLongPress: (Float, Rect, Rect, Float) -> Unit = remember(
                            playlist, sourceKey, editorialOverlay, heroBottomBlurEffect, menuHandlers.openPlaylistMenu, metrics.portraitCornerRadiusDp,
                        ) {
                            { anchorY, restingBounds, liftedBounds, liftedScale ->
                                menuHandlers.openPlaylistMenu(
                                    playlist,
                                    sourceKey,
                                    editorialOverlay.subtitle,
                                    HomePreviewTriggerBounds(anchorY, restingBounds, restingBounds, liftedBounds, liftedScale),
                                    CoverArtTier.DETAIL_640,
                                    metrics.portraitCornerRadiusDp,
                                    AmContextMenuAlbumPreviewStyle.FULL_BLEED_HERO,
                                ) { painter, _, _ ->
                                    if (painter != null && heroBottomBlurEffect != null) {
                                        HomeHeroAlbumCardBottomBlurBackdrop(painter, heroBottomBlurEffect, Modifier.fillMaxSize())
                                    }
                                    HomeHeroAlbumCardEditorialOverlay(
                                        overlay = editorialOverlay,
                                        onPlayClick = null,
                                        hasBlurBackdrop = heroBottomBlurEffect != null && painter != null,
                                        showPlayButton = false,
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
                            onLongPress = onHeroLongPress,
                            metrics = metrics,
                            occurrence = occurrence,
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
                            val anchor = boundsRef.toAnchor(sourceKey, metrics.portraitCornerRadiusDp, editorialOverlay)
                            if (openPodcastWithZoom != null && anchor != null) openPodcastWithZoom(target, anchor) else actions.onOpenPodcast(target)
                        }
                        val openHeroPodcastFromPreview: (Rect) -> Boolean = { liveArtworkBounds ->
                            val anchor = boundsRef.toAnchor(sourceKey, metrics.portraitCornerRadiusDp, editorialOverlay)?.withFloatingPreviewOpening(
                                liveArtworkBoundsInRoot = liveArtworkBounds,
                                cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                                scrimAlpha = resolveAmContextMenuPreviewScrimAlpha(colors.isDark),
                            )
                            if (openPodcastWithZoom != null && anchor != null) {
                                openPodcastWithZoom(podcast, anchor)
                                true
                            } else {
                                actions.onOpenPodcast(podcast)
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
                            onClick = { openHeroPodcastTile(podcast) },
                            onLongPress = { anchorY, restingBounds, liftedBounds, liftedScale ->
                                menuHandlers.openPodcastMenu(
                                    podcast,
                                    sourceKey,
                                    editorialOverlay.subtitle,
                                    HomePreviewTriggerBounds(anchorY, restingBounds, restingBounds, liftedBounds, liftedScale),
                                    CoverArtTier.DETAIL_640,
                                    metrics.portraitCornerRadiusDp,
                                    AmContextMenuAlbumPreviewStyle.FULL_BLEED_HERO,
                                    openHeroPodcastTile,
                                    openHeroPodcastFromPreview,
                                ) { painter, _, _ ->
                                    if (painter != null && heroBottomBlurEffect != null) {
                                        HomeHeroAlbumCardBottomBlurBackdrop(painter, heroBottomBlurEffect, Modifier.fillMaxSize())
                                    }
                                    HomeHeroAlbumCardEditorialOverlay(
                                        overlay = editorialOverlay,
                                        onPlayClick = null,
                                        hasBlurBackdrop = heroBottomBlurEffect != null && painter != null,
                                        showPlayButton = false,
                                        modifier = Modifier.align(Alignment.BottomCenter),
                                    )
                                }
                            },
                            metrics = metrics,
                            dataId = podcast.id,
                            occurrence = occurrence,
                        )
                    }

                    is HomeShelfItem.SongItem -> {
                        val song = item.song
                        val sourceKey = "listen_now_hero_song_${song.id}"
                        val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                        val editorialOverlay = remember(item) { item.toHeroEditorialOverlay() }
                        val triggerPlay = {
                            if (song.isPodcastEpisode) actions.onPlayPodcastEpisode(song) else actions.onPlaySong(song)
                        }
                        HomeHeroGenericArtworkCard(
                            coverRequest = remember(song) { SubsonicCoverRequest.from(song, CoverArtTier.DETAIL_640) },
                            testTag = "hero_song_${song.id}",
                            editorialOverlay = editorialOverlay,
                            bottomBlurEffect = heroBottomBlurEffect,
                            placeholderIcon = hoistedMusicalNotes,
                            sourceKey = sourceKey,
                            boundsRef = boundsRef,
                            onClick = triggerPlay,
                            onLongPress = { anchorY, restingBounds, _, _ ->
                                contextMenu?.showSongMenu(
                                    song = song,
                                    anchorYFraction = anchorY,
                                    anchorBoundsInRoot = restingBounds,
                                    onPlayNext = songActions::playNext,
                                    onPlayLater = songActions::playLater,
                                    showQueueActions = true,
                                    onToggleStar = songActions::toggleStar,
                                    onShare = songActions::shareSong,
                                    onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                    onGoToAlbum = songActions::goToAlbum,
                                    onGoToPodcast = songActions::goToPodcast,
                                    onGoToArtists = songActions::goToArtists,
                                    onShowMediaInfo = songActions::showMediaInfo,
                                    onRateSong = songActions.rateSongCallbackFor(song),
                                )
                            },
                            metrics = metrics,
                            dataId = song.id,
                            occurrence = occurrence,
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
                            onClick = { actions.onOpenArtist(artist) },
                            onLongPress = null,
                            metrics = metrics,
                            dataId = artist.id,
                            occurrence = occurrence,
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
                            onClick = { actions.onOpenGenre(genre.name) },
                            onLongPress = null,
                            metrics = metrics,
                            dataId = genre.name,
                            occurrence = occurrence,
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
                            onClick = { actions.onPlayArtistRadio(artist) },
                            onLongPress = null,
                            metrics = metrics,
                            dataId = artist.id,
                            occurrence = occurrence,
                        )
                    }
                }
            }
        }
    }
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
    onPlaylistLongPress: (Playlist, String, String, HomePreviewTriggerBounds) -> Unit,
    metrics: HomeResponsiveMetrics = HomeResponsiveMetrics.Reference420,
    occurrence: Int? = null,
) {
    val colors = AmTheme.colors
    val playlist = item.playlist
    val context = LocalContext.current
    val anchorRegistry = LocalAnchorCardRegistry.current
    val customCoverPath = LocalCustomArtworkState.current.playlistCoverPath(playlist.serverId, playlist.id)
    val anchorKey = remember(playlist.serverId, playlist.id) { AnchorCardKey.Playlist(playlist.serverId, playlist.id) }
    val sourceKey = remember(section.testTagPrefix, playlist.id) { "${section.testTagPrefix}playlist_${playlist.id}" }
    val coverSignature = remember(playlist.serverId, playlist.id, playlist.coverArtId, customCoverPath) {
        resolvePlaylistCoverSignature(playlist, customCoverPath)
    }
    val cachedBridgePainter = remember(context, playlist.serverId, playlist.id, playlist.coverArtId, customCoverPath) {
        resolveCachedPlaylistCoverPainter(context, playlist, customCoverPath, CoverArtTier.GRID_400)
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
    val anticipationState = rememberLiquidMenuPressAnticipationState()
    val cardShape = metrics.squareCardShape
    val onTapPlaylist = remember(anchorRegistry, anchorKey, sourceKey, playlist, onOpenPlaylist) {
        {
            anchorRegistry?.selectSourceForNextTransition(anchorKey, sourceKey)
            onOpenPlaylist(playlist)
        }
    }
    val onOpenPlaylistCardMenu = remember(
        anchorRegistry, anchorKey, playlist, sourceKey, item.subtitle, onPlaylistLongPress, boundsRef, anticipationState,
    ) {
        { anchorY: Float, anchorBounds: Rect ->
            anchorRegistry?.selectSourceForNextTransition(anchorKey, sourceKey)
            val artworkBounds = boundsRef.currentUnclippedBoundsInRoot()
                ?: Rect(anchorBounds.left, anchorBounds.top, anchorBounds.right, anchorBounds.top + anchorBounds.width)
            val liftedScale = anticipationState.currentScale
            onPlaylistLongPress(
                playlist,
                sourceKey,
                item.subtitle,
                HomePreviewTriggerBounds(
                    anchorY = anchorY,
                    restingAnchorBounds = anchorBounds,
                    restingArtworkBounds = artworkBounds,
                    liftedArtworkBounds = computeAnticipationLiftedBounds(artworkBounds, liftedScale),
                    liftedScale = liftedScale,
                ),
            )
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
                dataId = playlist.id,
                entryId = sourceKey,
                occurrence = occurrence,
                onClick = onTapPlaylist,
                onLongClick = { onOpenPlaylistCardMenu(0.5f, boundsRef.currentUnclippedBoundsInRoot() ?: Rect.Zero) },
            )
            .testTag(sourceKey)
            .amContextMenuAnchorTrigger(
                onTap = onTapPlaylist,
                anchorId = sourceKey,
                mergeDescendants = true,
                anticipationState = anticipationState,
                onOpenMenu = onOpenPlaylistCardMenu,
            ),
    ) {
        Box(
            modifier = Modifier
                .size(cardMetrics.coverSize)
                .anchorCardSource(
                    key = anchorKey,
                    cornerRadiusDp = metrics.squareCornerRadiusDp.dp,
                    isHeroCard = true,
                    hasEditorialBridge = false,
                    sourceId = sourceKey,
                )
                .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                .liquidMenuPressAnticipation(anticipationState, cardShape, colors.isDark),
        ) {
            PlaylistCoverArtwork(
                playlist = playlist,
                tier = CoverArtTier.GRID_400,
                contentDescription = null,
                shape = cardShape,
                onPainterLoaded = { painter ->
                    loadedPainter = painter
                    anchorRegistry?.updatePainter(anchorKey, painter, sourceId = sourceKey)
                },
                modifier = Modifier.fillMaxSize(),
                placeholderContent = cardPlaceholder,
            )
        }
        Spacer(modifier = Modifier.height(cardMetrics.verticalSpacing))
        HomeCardTitleWithExplicitBadge(
            text = item.title,
            style = cardTitleStyle,
            slotHeight = cardMetrics.titleSlotHeight,
            isExplicit = item.isExplicit,
        )
        Spacer(modifier = Modifier.height(cardMetrics.titleToArtistSpacing))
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
    onPodcastLongPress: (Podcast, String, String, HomePreviewTriggerBounds, (Podcast) -> Unit, (Rect) -> Boolean) -> Unit,
    metrics: HomeResponsiveMetrics = HomeResponsiveMetrics.Reference420,
    occurrence: Int? = null,
) {
    val colors = AmTheme.colors
    val podcast = item.podcast
    val zoomController = LocalAlbumZoomController.current
    val openPodcastWithZoom = LocalAlbumZoomPodcastOpener.current
    val sourceKey = remember(section.testTagPrefix, podcast.id) { "${section.testTagPrefix}podcast_${podcast.id}" }
    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
    val anticipationState = rememberLiquidMenuPressAnticipationState()
    val cardShape = metrics.squareCardShape
    val openPodcastTile: (Podcast) -> Unit = { target ->
        val anchor = boundsRef.toAnchor(sourceKey = sourceKey, cornerRadiusDp = metrics.squareCornerRadiusDp)
        if (openPodcastWithZoom != null && anchor != null) openPodcastWithZoom(target, anchor) else onOpenPodcast(target)
    }
    val openPodcastFromPreview: (Rect) -> Boolean = { liveArtworkBounds ->
        val anchor = boundsRef.toAnchor(sourceKey = sourceKey, cornerRadiusDp = metrics.squareCornerRadiusDp)
            ?.withFloatingPreviewOpening(liveArtworkBounds, AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP)
        if (openPodcastWithZoom != null && anchor != null) {
            openPodcastWithZoom(podcast, anchor)
            true
        } else {
            onOpenPodcast(podcast)
            false
        }
    }
    val openPodcastMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
        val artworkBounds = boundsRef.currentUnclippedBoundsInRoot()
            ?: Rect(anchorBounds.left, anchorBounds.top, anchorBounds.right, anchorBounds.top + anchorBounds.width)
        val liftedScale = anticipationState.currentScale
        onPodcastLongPress(
            podcast,
            sourceKey,
            item.subtitle,
            HomePreviewTriggerBounds(
                anchorY = anchorY,
                restingAnchorBounds = anchorBounds,
                restingArtworkBounds = artworkBounds,
                liftedArtworkBounds = computeAnticipationLiftedBounds(artworkBounds, liftedScale),
                liftedScale = liftedScale,
            ),
            openPodcastTile,
            openPodcastFromPreview,
        )
    }
    Column(
        modifier = Modifier
            .width(cardMetrics.coverSize)
            .height(cardMetrics.rowHeight)
            .automationTarget(
                id = "home.section.item",
                type = AutomationTargetType.ALBUM_CARD,
                label = item.title,
                dataId = podcast.id,
                entryId = sourceKey,
                occurrence = occurrence,
                onClick = { openPodcastTile(podcast) },
                onLongClick = { openPodcastMenu(0.5f, boundsRef.currentUnclippedBoundsInRoot() ?: Rect.Zero) },
            )
            .testTag(sourceKey)
            .amContextMenuAnchorTrigger(
                onTap = { openPodcastTile(podcast) },
                anchorId = sourceKey,
                mergeDescendants = true,
                anticipationState = anticipationState,
                onOpenMenu = openPodcastMenu,
            ),
    ) {
        val podcastCoverRequest = remember(podcast.serverId, podcast.coverArt) {
            SubsonicCoverRequest.fromPodcast(podcast, CoverArtTier.GRID_400)
        }
        Box(
            modifier = Modifier
                .size(cardMetrics.coverSize)
                .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                .liquidMenuPressAnticipation(anticipationState, cardShape, colors.isDark),
        ) {
            AmCoverArtwork(
                request = podcastCoverRequest,
                contentDescription = null,
                shape = cardShape,
                onPainterLoaded = { painter -> zoomController?.registerSourceCoverPainter(sourceKey, painter) },
                modifier = Modifier.fillMaxSize(),
                placeholderContent = podcastCardPlaceholder,
            )
        }
        Spacer(modifier = Modifier.height(cardMetrics.verticalSpacing))
        HomeCardTitleWithExplicitBadge(
            text = item.title,
            style = cardTitleStyle,
            slotHeight = cardMetrics.titleSlotHeight,
            isExplicit = item.isExplicit,
        )
        Spacer(modifier = Modifier.height(cardMetrics.titleToArtistSpacing))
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
    metrics: HomeResponsiveMetrics = HomeResponsiveMetrics.Reference420,
    occurrence: Int? = null,
) {
    val colors = AmTheme.colors
    val song = item.song
    val sourceKey = remember(section.testTagPrefix, song.id) { "${section.testTagPrefix}song_${song.id}" }
    val anticipationState = rememberLiquidMenuPressAnticipationState()
    val cardShape = metrics.squareCardShape
    Column(
        modifier = Modifier
            .width(cardMetrics.coverSize)
            .height(cardMetrics.rowHeight)
            .automationTarget(
                id = "home.section.item",
                type = AutomationTargetType.BUTTON,
                label = item.title,
                dataId = song.id,
                entryId = sourceKey,
                occurrence = occurrence,
                onClick = { onPlaySong(song) },
                onLongClick = { onSongLongPress(song, 0.5f, Rect.Zero) },
            )
            .testTag(sourceKey)
            .amContextMenuAnchorTrigger(
                onTap = { onPlaySong(song) },
                anchorId = sourceKey,
                mergeDescendants = true,
                anticipationState = anticipationState,
                onOpenMenu = { anchorY, anchorBounds -> onSongLongPress(song, anchorY, anchorBounds) },
            ),
    ) {
        val songCoverRequest = remember(song) { SubsonicCoverRequest.from(song, CoverArtTier.GRID_400) }
        Box(
            modifier = Modifier
                .size(cardMetrics.coverSize)
                .liquidMenuPressAnticipation(anticipationState, cardShape, colors.isDark),
        ) {
            AmCoverArtwork(
                request = songCoverRequest,
                contentDescription = null,
                shape = cardShape,
                modifier = Modifier.fillMaxSize(),
                placeholderContent = cardPlaceholder,
            )
        }
        Spacer(modifier = Modifier.height(cardMetrics.verticalSpacing))
        HomeCardTitleWithExplicitBadge(
            text = item.title,
            style = cardTitleStyle,
            slotHeight = cardMetrics.titleSlotHeight,
            isExplicit = item.isExplicit,
        )
        Spacer(modifier = Modifier.height(cardMetrics.titleToArtistSpacing))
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
    occurrence: Int? = null,
) {
    val colors = AmTheme.colors
    val artist = item.artist
    val sourceKey = remember(section.testTagPrefix, artist.id) { "${section.testTagPrefix}artist_${artist.id}" }
    val cardInteraction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .width(cardMetrics.coverSize)
            .height(cardMetrics.rowHeight)
            .automationTarget(
                id = "home.section.item",
                type = AutomationTargetType.ALBUM_CARD,
                label = item.title,
                dataId = artist.id,
                entryId = sourceKey,
                occurrence = occurrence,
                onClick = { onOpenArtist(artist) },
            )
            .testTag(sourceKey)
            .clickable(interactionSource = cardInteraction, indication = null) { onOpenArtist(artist) },
        horizontalAlignment = Alignment.CenterHorizontally,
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
        Spacer(modifier = Modifier.height(cardMetrics.verticalSpacing))
        HomeCarouselSingleLineText(
            text = item.title,
            style = cardTitleStyle,
            slotHeight = cardMetrics.titleSlotHeight,
        )
        Spacer(modifier = Modifier.height(cardMetrics.titleToArtistSpacing))
        HomeCarouselSingleLineText(
            text = item.subtitle,
            style = cardArtistStyle,
            slotHeight = cardMetrics.artistSlotHeight,
        )
    }
}
