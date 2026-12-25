package com.amplayer.navidrome.ui.plugin

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.ui.LibrarySubPageLargeTitle
import com.amplayer.navidrome.ui.LibrarySubPageScaffold
import com.amplayer.navidrome.ui.common.PluginAndPodcastIcons
import com.amplayer.navidrome.ui.common.formatPodcastCompactMeta
import com.amplayer.navidrome.ui.common.fromPodcast
import com.amplayer.navidrome.ui.common.podcast
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomPodcastOpener
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.withFloatingPreviewOpening
import com.amplayer.navidrome.ui.showPodcastMenu
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.MochiRefreshIndicator
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.mochiRefreshHold
import ui.feice.mochi.basic.rememberMochiRefreshState
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect

/**
 * Reusable 2-column G2 squircle artwork card for podcasts across Library Root, Favorites,
 * Podcasts, and Custom Library Sections.
 */
@Composable
internal fun PodcastGridCard(
    podcast: Podcast,
    sourceKey: String,
    onOpenPodcast: (Podcast) -> Unit,
    onPlayPodcastLatest: (Podcast) -> Unit,
    canToggleSubscribe: Boolean,
    isSubscribed: Boolean,
    onToggleSubscribe: ((Podcast) -> Unit)?,
    modifier: Modifier = Modifier,
    deferColdLoad: Boolean = false,
) {
    val colors = AmTheme.colors
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val zoomController = LocalAlbumZoomController.current
    val openPodcastWithZoom = LocalAlbumZoomPodcastOpener.current
    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
    val subtitle = remember(podcast.host, podcast.episodeCount, podcast.category) {
        formatPodcastCompactMeta(podcast)
    }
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
        modifier = modifier
            .testTag("podcast_grid_card_${podcast.id}")
            .amContextMenuAnchorTrigger(
                onTap = { openPodcastTile(podcast) },
                anchorId = sourceKey,
                onOpenMenu = { anchorY, anchorBounds ->
                    val artworkBounds = boundsRef.currentUnclippedBoundsInRoot()
                        ?: Rect(
                            anchorBounds.left,
                            anchorBounds.top,
                            anchorBounds.right,
                            anchorBounds.top + anchorBounds.width,
                        )
                    contextMenu?.showPodcastMenu(
                        podcast = podcast,
                        anchorYFraction = anchorY,
                        anchorBoundsInRoot = anchorBounds,
                        anchorId = sourceKey,
                        isDarkSurface = colors.isDark,
                        backdrop = appMenuBackdrop,
                        accentColor = colors.brandPrimary,
                        previewCard = AmContextMenuAlbumPreview(
                            title = podcast.title,
                            subtitle = subtitle,
                            coverRequest = SubsonicCoverRequest.fromPodcast(podcast, CoverArtTier.GRID_400),
                            sourceArtworkBoundsInRoot = artworkBounds,
                            sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                            onPreviewClick = openPodcastFromPreview,
                        ),
                        onPlayLatest = onPlayPodcastLatest,
                        onOpenDetail = openPodcastTile,
                        canToggleSubscribe = canToggleSubscribe,
                        isSubscribed = isSubscribed,
                        onToggleSubscribe = onToggleSubscribe,
                    )
                },
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AmCoverArtwork(
            request = SubsonicCoverRequest.fromPodcast(podcast, CoverArtTier.GRID_400),
            contentDescription = podcast.title,
            shape = AmArtworkRadii.GridCardShape,
            deferColdLoad = deferColdLoad,
            onPainterLoaded = { painter ->
                zoomController?.registerSourceCoverPainter(sourceKey, painter)
            },
            modifier = Modifier
                .fillMaxWidth()
                .albumZoomSourceArtwork(
                    sourceKey = sourceKey,
                    boundsRef = boundsRef,
                )
                .weiloCardPressFeedback(shape = AmArtworkRadii.GridCardShape),
            placeholderContent = {
                Image(
                    painter = rememberVectorPainter(WeiloMochiIcons.podcast(selected = false)),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(28.dp),
                )
            },
        )
        Text(
            text = podcast.title,
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotEmpty()) {
            Text(
                text = subtitle,
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Library → 播客 screen displaying subscribed podcasts (with auth prompt if logged out) and an
 * optional「推荐播客」2-column discovery grid below when the active plugin supports it.
 */
@Composable
internal fun LibraryPodcastsScreen(
    subscribedPodcasts: ImmutableList<Podcast>,
    recommendPodcasts: ImmutableList<Podcast> = persistentListOf(),
    supportsSubscribedPodcasts: Boolean,
    supportsRecommendPodcasts: Boolean,
    showPluginSignInPrompt: Boolean,
    isLoadingSubscribed: Boolean,
    hasMoreSubscribed: Boolean,
    isLoadingRecommend: Boolean,
    hasMoreRecommend: Boolean,
    canToggleSubscribe: Boolean,
    isPodcastSubscribed: (Podcast) -> Boolean,
    onEnsureLoaded: () -> Unit,
    onLoadMoreSubscribed: () -> Unit,
    onLoadMoreRecommend: () -> Unit,
    onOpenPodcast: (Podcast) -> Unit,
    onPlayPodcastLatest: (Podcast) -> Unit,
    onToggleSubscribe: ((Podcast) -> Unit)?,
    onOpenPluginAuth: (() -> Unit)?,
    onBack: () -> Unit,
    onRefresh: (() -> Unit)? = null,
    subscribedErrorMessage: String? = null,
    subscribedErrorRemediation: PluginErrorRemediation? = null,
    recommendErrorMessage: String? = null,
    recommendErrorRemediation: PluginErrorRemediation? = null,
    onOpenPluginAuthWithTab: ((PluginAuthTab?) -> Unit)? = null,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    gridState: LazyGridState = rememberLazyGridState(),
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val latestOnEnsureLoaded by rememberUpdatedState(onEnsureLoaded)
    val latestOnRefresh by rememberUpdatedState(onRefresh ?: onEnsureLoaded)
    val latestOnLoadMoreSubscribed by rememberUpdatedState(onLoadMoreSubscribed)
    val latestOnLoadMoreRecommend by rememberUpdatedState(onLoadMoreRecommend)
    val latestIsLoadingAny by rememberUpdatedState(isLoadingSubscribed || isLoadingRecommend)
    val resolveAuthLauncher: ((PluginAuthTab?) -> Unit)? = onOpenPluginAuthWithTab
        ?: onOpenPluginAuth?.let { fn -> { _ -> fn() } }

    val overscroll = rememberMochiOverscrollEffect()
    val refreshState = rememberMochiRefreshState(
        overscroll = overscroll,
        onRefresh = {
            latestOnRefresh()
            withTimeoutOrNull(250L) {
                snapshotFlow { latestIsLoadingAny }.first { it }
            }
            if (latestIsLoadingAny) {
                withTimeoutOrNull(12_000L) {
                    snapshotFlow { latestIsLoadingAny }.first { !it }
                }
            } else {
                delay(200L)
            }
        },
    )

    LaunchedEffect(Unit) {
        latestOnEnsureLoaded()
    }

    LaunchedEffect(
        gridState,
        subscribedPodcasts.size,
        recommendPodcasts.size,
        hasMoreSubscribed,
        isLoadingSubscribed,
        hasMoreRecommend,
        isLoadingRecommend,
        showPluginSignInPrompt,
    ) {
        snapshotFlow {
            val info = gridState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to info.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (total <= 0 || lastVisible < total - 4) return@collect
            if (supportsSubscribedPodcasts && !showPluginSignInPrompt && hasMoreSubscribed && !isLoadingSubscribed) {
                latestOnLoadMoreSubscribed()
            } else if (supportsRecommendPodcasts && hasMoreRecommend && !isLoadingRecommend) {
                latestOnLoadMoreRecommend()
            }
        }
    }

    BindDockScrollMinimization(
        gridState = gridState, onScrollMinimizedChanged = onScrollMinimizedChanged, allowUpwardExpand = true,
    )
    val collapseState = rememberLargeTitleCollapseState(gridState)
    RegisterAutomationScrollContainer("library.podcasts", gridState = gridState, collapseState = collapseState)
    val pageTitle = stringResource(R.string.podcast_title)

    LibrarySubPageScaffold(
        pageTitle = pageTitle,
        testTag = "library_subpage_podcasts",
        collapseState = collapseState,
        onBack = onBack,
        handleSystemBack = handleSystemBack,
        modifier = modifier,
    ) { contentPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            state = gridState,
            overscrollEffect = overscroll,
            modifier = Modifier
                .fillMaxSize()
                .mochiRefreshHold(refreshState)
                .testTag("library_podcasts_grid"),
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            item(
                key = "subpage_large_title",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                LibrarySubPageLargeTitle(
                    title = pageTitle,
                    collapseState = collapseState,
                    bottomPadding = 12.dp,
                )
            }

            if (supportsSubscribedPodcasts) {
                if (showPluginSignInPrompt && onOpenPluginAuth != null) {
                    item(
                        key = "podcasts_signin",
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        PluginLibrarySignInCard(
                            onSignIn = onOpenPluginAuth,
                            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                        )
                    }
                } else {
                    item(
                        key = "podcasts_subscribed_header",
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp, bottom = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.podcast_subscribed_title),
                                style = AmTheme.typography.title3.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.labelPrimary,
                            )
                            if (subscribedPodcasts.isNotEmpty()) {
                                Text(
                                    text = stringResource(R.string.favorites_podcasts_count, subscribedPodcasts.size),
                                    style = AmTheme.typography.caption1.tabularNumbers,
                                    color = colors.labelSecondary,
                                )
                            }
                        }
                    }

                    if (subscribedPodcasts.isEmpty() && isLoadingSubscribed) {
                        item(
                            key = "podcasts_subscribed_loading",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 36.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                WeiloMochiActivityIndicator(
                                    size = 24.dp,
                                    color = colors.brandPrimary,
                                )
                            }
                        }
                    } else if (subscribedPodcasts.isEmpty() && !subscribedErrorMessage.isNullOrBlank()) {
                        item(
                            key = "podcasts_subscribed_error",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            PluginErrorBanner(
                                message = subscribedErrorMessage,
                                remediation = subscribedErrorRemediation,
                                onRetry = onRefresh ?: onEnsureLoaded,
                                onOpenPluginAuth = resolveAuthLauncher,
                                modifier = Modifier.padding(bottom = 12.dp),
                            )
                        }
                    } else if (subscribedPodcasts.isEmpty() && !supportsRecommendPodcasts) {
                        item(
                            key = "podcasts_subscribed_empty",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            MochiEmptyState(
                                title = stringResource(R.string.favorites_empty_podcasts_title),
                                message = stringResource(R.string.favorites_empty_podcasts_message),
                                icon = {
                                    WeiloMochiIcon(
                                        spec = PluginAndPodcastIcons.Podcast,
                                        selected = false,
                                        size = 40.dp,
                                    )
                                },
                                modifier = Modifier
                                    .padding(top = 24.dp)
                                    .testTag("library_podcasts_empty"),
                            )
                        }
                    } else if (subscribedPodcasts.isEmpty()) {
                        item(
                            key = "podcasts_subscribed_empty_inline",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            Text(
                                text = stringResource(R.string.favorites_empty_podcasts_message),
                                style = AmTheme.typography.subhead,
                                color = colors.labelSecondary,
                                modifier = Modifier.padding(bottom = 16.dp),
                            )
                        }
                    } else {
                        gridItems(
                            items = subscribedPodcasts,
                            key = { podcast -> "sub_podcast_${podcast.id}" },
                            contentType = { "podcast_grid_card" },
                        ) { podcast ->
                            PodcastGridCard(
                                podcast = podcast,
                                sourceKey = "library_sub_podcast_${podcast.id}",
                                onOpenPodcast = onOpenPodcast,
                                onPlayPodcastLatest = onPlayPodcastLatest,
                                canToggleSubscribe = canToggleSubscribe,
                                isSubscribed = isPodcastSubscribed(podcast),
                                onToggleSubscribe = onToggleSubscribe,
                                deferColdLoad = isNavTransitioning,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 16.dp),
                            )
                        }
                        if (isLoadingSubscribed) {
                            item(
                                key = "podcasts_subscribed_append_loading",
                                span = { GridItemSpan(maxLineSpan) },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WeiloMochiActivityIndicator(
                                        size = 20.dp,
                                        color = colors.brandPrimary,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (supportsRecommendPodcasts) {
                item(
                    key = "podcasts_recommend_header",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    Text(
                        text = stringResource(R.string.podcast_recommend_title),
                        style = AmTheme.typography.title3.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.labelPrimary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp, bottom = 12.dp)
                            .testTag("library_podcasts_recommend_header"),
                    )
                }

                if (recommendPodcasts.isEmpty() && isLoadingRecommend) {
                    item(
                        key = "podcasts_recommend_loading",
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 36.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            WeiloMochiActivityIndicator(
                                size = 24.dp,
                                color = colors.brandPrimary,
                            )
                        }
                    }
                } else if (recommendPodcasts.isEmpty() && !recommendErrorMessage.isNullOrBlank()) {
                    item(
                        key = "podcasts_recommend_error",
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        PluginErrorBanner(
                            message = recommendErrorMessage,
                            remediation = recommendErrorRemediation,
                            onRetry = onRefresh ?: onEnsureLoaded,
                            onOpenPluginAuth = resolveAuthLauncher,
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                    }
                } else if (recommendPodcasts.isEmpty() && !supportsSubscribedPodcasts) {
                    item(
                        key = "podcasts_recommend_empty",
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        MochiEmptyState(
                            title = stringResource(R.string.favorites_empty_podcasts_title),
                            message = stringResource(R.string.favorites_empty_podcasts_message),
                            icon = {
                                WeiloMochiIcon(
                                    spec = PluginAndPodcastIcons.Podcast,
                                    selected = false,
                                    size = 40.dp,
                                )
                            },
                            modifier = Modifier.padding(top = 24.dp),
                        )
                    }
                } else {
                    gridItems(
                        items = recommendPodcasts,
                        key = { podcast -> "rec_podcast_${podcast.id}" },
                        contentType = { "podcast_grid_card" },
                    ) { podcast ->
                        PodcastGridCard(
                            podcast = podcast,
                            sourceKey = "library_rec_podcast_${podcast.id}",
                            onOpenPodcast = onOpenPodcast,
                            onPlayPodcastLatest = onPlayPodcastLatest,
                            canToggleSubscribe = canToggleSubscribe,
                            isSubscribed = isPodcastSubscribed(podcast),
                            onToggleSubscribe = onToggleSubscribe,
                            deferColdLoad = isNavTransitioning,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 16.dp),
                        )
                    }
                    if (isLoadingRecommend) {
                        item(
                            key = "podcasts_recommend_append_loading",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                WeiloMochiActivityIndicator(
                                    size = 20.dp,
                                    color = colors.brandPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }
        MochiRefreshIndicator(
            state = refreshState,
            color = colors.brandPrimary,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = contentPadding.calculateTopPadding()),
        )
        }
    }
}
