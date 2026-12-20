package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButtonGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiProgressBar
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTrackListSkeleton
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidmenu.LocalLiquidMenuDragSession
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.PluginAndPodcastIcons
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.common.computeEpisodeResumeFraction
import com.amplayer.navidrome.ui.common.findEpisodeResumeProgress
import com.amplayer.navidrome.ui.common.formatEpisodeMetaLine
import com.amplayer.navidrome.ui.common.formatEpisodeRemainingLabel
import com.amplayer.navidrome.ui.common.formatPodcastSubscriberCount
import com.amplayer.navidrome.ui.common.fromPodcast
import com.amplayer.navidrome.ui.common.podcast
import com.amplayer.navidrome.ui.common.resolveEpisodeResumePositionMs
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomHeroPreview
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.albumCoverSwipeDismiss
import com.amplayer.navidrome.ui.navigation.albumPagePullToDismiss
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.navigation.isAlbumListSettledAtTop
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.distinctUntilChanged
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect

private val PODCAST_CONTENT_HORIZONTAL_PADDING = 20.dp
private const val PODCAST_LOAD_MORE_PREFETCH_THRESHOLD = 10
private const val PODCAST_DETAIL_MORE_ANCHOR_ID = "podcast_detail_more_menu"

@Composable
fun PodcastDetailScreen(
    podcastSummary: Podcast?,
    podcastDetail: PluginPodcastDetail?,
    isLoading: Boolean,
    sortOrder: PodcastEpisodeSortOrder,
    onSelectSortOrder: (PodcastEpisodeSortOrder) -> Unit,
    episodeResumeMap: Map<String, EpisodeResumeProgress>,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlayEpisodes: (Podcast, List<Song>, startIndex: Int) -> Unit,
    onPlayLatestEpisode: ((Podcast) -> Unit)? = null,
    showSubscribeAction: Boolean = false,
    isSubscribed: Boolean = false,
    onToggleSubscribe: ((Podcast) -> Unit)? = null,
    onPlayNext: (Song) -> Unit = LocalSongActions.current::playNext,
    onPlayLater: (Song) -> Unit = LocalSongActions.current::playLater,
    onToggleStar: (Song) -> Unit = LocalSongActions.current::toggleStar,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit = LocalSongActions.current::goToArtists,
    onShowMediaInfo: (Song) -> Unit = LocalSongActions.current::showMediaInfo,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
    hasMoreEpisodes: Boolean = false,
    isLoadingMoreEpisodes: Boolean = false,
    loadMoreEpisodesError: String? = null,
    onLoadMoreEpisodes: (() -> Unit)? = null,
    errorMessage: String? = null,
    errorRemediation: PluginErrorRemediation? = null,
    onRetry: (() -> Unit)? = null,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
    isZoomTransitioning: Boolean = false,
    hideHeroArtworkProvider: (() -> Boolean)? = null,
    topChromeAlphaProvider: (() -> Float)? = null,
    onHeroArtworkLocalBoundsChanged: ((Rect) -> Unit)? = null,
    zoomController: AlbumZoomController? = null,
    modifier: Modifier = Modifier,
) {
    if (handleSystemBack) {
        BackHandler(onBack = onBack)
    }

    val colors = AmTheme.colors
    val haptics = rememberAmHaptics()
    val isNavTransitioning = LocalIsNavTransitioning.current
    val bottomClearance = LocalAmBottomChromePadding.current
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = false,
    )
    val collapseState = rememberLargeTitleCollapseState(
        listState = listState,
        collapseStartDp = 150.dp,
        collapseEndDp = 230.dp,
        pinThresholdDp = 200.dp,
    )
    val scrollBackdrop = rememberLiquidBackdrop()
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val isHostedInAlbumZoom = zoomController != null
    val isOccludedByAlbumZoom = !isHostedInAlbumZoom &&
        albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    val topBarBackdropEnabled = if (isHostedInAlbumZoom) true else !isOccludedByAlbumZoom && browseBackdropAllowed()
    val cornerGlassSpec = remember(colors.isDark) {
        resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
    }
    val glassTier = LocalLiquidGlassTier.current
    val density = LocalDensity.current
    val liquidMenuSession = LocalLiquidMenuDragSession.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topChromeClearance = statusBarTop + AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight
    val podcastTopChromeKey = remember { AlbumZoomTopChromeKey() }
    val podcastOverscroll = rememberMochiOverscrollEffect()
    val isZoomPullActive = zoomController != null &&
        (zoomController.phase == JellyZoomPhase.DRAGGING || zoomController.isTransitioning)
    val isListSettledAtTop: () -> Boolean = {
        isAlbumListSettledAtTop(
            firstVisibleItemIndex = listState.firstVisibleItemIndex,
            firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
            overscrollOffsetYPx = podcastOverscroll.offset.y,
        )
    }
    val isPagePullDismissBlocked: () -> Boolean = {
        contextMenu?.isVisible == true ||
            liquidMenuSession?.isDragging == true ||
            liquidMenuSession?.isOverlayVisible == true
    }
    var podcastRootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val podcast = podcastDetail?.podcast ?: podcastSummary
    val episodes = podcastDetail?.episodes.orEmpty()

    val latestOnLoadMore by rememberUpdatedState(onLoadMoreEpisodes)
    val latestHasMore by rememberUpdatedState(hasMoreEpisodes)
    val latestIsLoadingMore by rememberUpdatedState(isLoadingMoreEpisodes)
    val latestLoadMoreError by rememberUpdatedState(loadMoreEpisodesError)
    LaunchedEffect(listState, hasMoreEpisodes, isLoadingMoreEpisodes, loadMoreEpisodesError, episodes.size) {
        if (!hasMoreEpisodes || isLoadingMoreEpisodes || loadMoreEpisodesError != null || onLoadMoreEpisodes == null) {
            return@LaunchedEffect
        }
        snapshotFlow {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to layout.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (
                total > 0 &&
                lastVisible >= total - PODCAST_LOAD_MORE_PREFETCH_THRESHOLD &&
                latestHasMore &&
                !latestIsLoadingMore &&
                latestLoadMoreError == null
            ) {
                latestOnLoadMore?.invoke()
            }
        }
    }

    // Locate the most recently updated in-progress episode (uncompleted with >5s progress) for the
    // primary "继续收听" CTA; otherwise play the latest episode.
    val inProgressResumeIndex = remember(episodes, episodeResumeMap) {
        var bestIdx = -1
        var bestUpdatedAt = Long.MIN_VALUE
        episodes.forEachIndexed { idx, ep ->
            val progress = findEpisodeResumeProgress(ep, episodeResumeMap)
            if (progress != null && resolveEpisodeResumePositionMs(ep, progress) > 0L) {
                if (progress.updatedAtMs >= bestUpdatedAt) {
                    bestUpdatedAt = progress.updatedAtMs
                    bestIdx = idx
                }
            }
        }
        bestIdx
    }
    var descriptionExpanded by rememberSaveable(podcast?.id) { mutableStateOf(false) }
    var descriptionHasOverflow by remember(podcast?.id, podcast?.description) { mutableStateOf(false) }

    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
    val heroCoverRequest = remember(podcast?.serverId, podcast?.coverArt) {
        podcast?.let { SubsonicCoverRequest.fromPodcast(it, CoverArtTier.DETAIL_640) }
    }
    val zoomHeroPreview = LocalAlbumZoomHeroPreview.current?.takeIf { preview ->
        val identity = heroCoverRequest?.artworkIdentityKey
        preview.painter != null &&
            (identity == null || preview.artworkIdentityKey.isBlank() || preview.artworkIdentityKey == identity)
    }
    CompositionLocalProvider(
        LocalLiquidGlassPalette provides null,
        LocalAlbumZoomTopChromeKey provides podcastTopChromeKey,
    ) {
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        podcastRootCoords = coords
                    }
                }
                .testTag("podcast_detail_screen"),
        ) {
            val viewportWidthPx = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
            val viewportHeightPx = with(density) { maxHeight.toPx().coerceAtLeast(1f) }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .albumPagePullToDismiss(
                        controller = zoomController,
                        isAtListTop = isListSettledAtTop,
                        isBlocked = isPagePullDismissBlocked,
                        viewportWidthPx = { viewportWidthPx },
                        viewportHeightPx = { viewportHeightPx },
                    )
                    .liquidGlassSource(
                        backdrop = scrollBackdrop,
                        enabled = topBarBackdropEnabled,
                        freezeRecording = { isZoomTransitioning || isNavTransitioning },
                        onDrawOverlay = if (!isHostedInAlbumZoom && albumZoomController?.isActive == true) {
                            { backdropOriginInRoot ->
                                albumZoomController.drawPatchedSourceArtworkInBackdrop(
                                    key = podcastTopChromeKey,
                                    backdropOriginInRoot = backdropOriginInRoot,
                                    drawScope = this,
                                )
                            }
                        } else {
                            null
                        },
                        maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.bgCanvas),
                )

                LazyColumn(
                    state = listState,
                    overscrollEffect = if (isZoomPullActive) null else podcastOverscroll,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("podcast_detail_list"),
                    contentPadding = PaddingValues(bottom = bottomClearance + 24.dp),
                ) {
                    if (podcast != null) {
                        item(key = "podcast_hero") {
                            DisposableEffect(
                                zoomController,
                                zoomController?.openSessionId,
                                podcast.serverId,
                                podcast.id,
                            ) {
                                zoomController?.setHeroArtworkComposed(true)
                                onDispose {
                                    zoomController?.setHeroArtworkComposed(false)
                                }
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .padding(
                                        start = PODCAST_CONTENT_HORIZONTAL_PADDING,
                                        end = PODCAST_CONTENT_HORIZONTAL_PADDING,
                                        top = AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight + 10.dp,
                                        bottom = 14.dp,
                                    ),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .albumCoverSwipeDismiss(
                                            controller = zoomController,
                                            isAtListTop = isListSettledAtTop,
                                            viewportWidthPx = { viewportWidthPx },
                                            viewportHeightPx = { viewportHeightPx },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AmCoverArtwork(
                                        request = heroCoverRequest,
                                        contentDescription = podcast.title,
                                        shape = AmShapes.ArtworkHero,
                                        deferColdLoad = isZoomTransitioning || isNavTransitioning,
                                        retainPreviousOnRequestChange = true,
                                        initialPainter = zoomHeroPreview?.painter,
                                        modifier = Modifier
                                            .size(220.dp)
                                            .testTag("podcast_detail_hero_artwork")
                                            .onGloballyPositioned { heroCoords ->
                                                val root = podcastRootCoords
                                                if (
                                                    onHeroArtworkLocalBoundsChanged != null &&
                                                    root != null &&
                                                    root.isAttached &&
                                                    heroCoords.isAttached
                                                ) {
                                                    val localRect = root.localBoundingBoxOf(
                                                        sourceCoordinates = heroCoords,
                                                        clipBounds = false,
                                                    )
                                                    if (!localRect.isEmpty) {
                                                        onHeroArtworkLocalBoundsChanged(localRect)
                                                    }
                                                }
                                            }
                                            .graphicsLayer {
                                                alpha = if (hideHeroArtworkProvider?.invoke() == true) 0f else 1f
                                            },
                                        placeholderContent = {
                                            Image(
                                                painter = rememberVectorPainter(WeiloMochiIcons.podcast(selected = false)),
                                                contentDescription = null,
                                                colorFilter = ColorFilter.tint(colors.labelTertiary),
                                                modifier = Modifier.size(52.dp),
                                            )
                                        },
                                    )
                                }

                                Spacer(modifier = Modifier.height(4.dp))

                                Text(
                                    text = podcast.title,
                                    style = AmTheme.typography.title2.copy(textAlign = TextAlign.Center),
                                    color = colors.labelPrimary,
                                )

                                val podcastContext = LocalContext.current
                                val metaSummary = remember(
                                    podcast.host,
                                    podcast.category,
                                    podcast.episodeCount,
                                    podcast.subscriberCount,
                                    episodes.size,
                                    podcastContext,
                                ) {
                                    buildList {
                                        podcast.host.trim().takeIf { it.isNotEmpty() }?.let(::add)
                                        podcast.category.trim().takeIf { it.isNotEmpty() }?.let(::add)
                                        val count = maxOf(podcast.episodeCount, episodes.size)
                                        if (count > 0) {
                                            add(podcastContext.getString(R.string.bm_podcast_episodes_short, count))
                                        }
                                        formatPodcastSubscriberCount(podcast.subscriberCount, context = podcastContext)
                                            .takeIf { it.isNotEmpty() }
                                            ?.let(::add)
                                    }.joinToString(" · ")
                                }
                                if (metaSummary.isNotEmpty()) {
                                    Text(
                                        text = metaSummary,
                                        style = AmTheme.typography.subhead.tabularNumbers.copy(
                                            textAlign = TextAlign.Center,
                                        ),
                                        color = colors.labelSecondary,
                                    )
                                }

                                val cleanedDesc = podcast.description.trim()
                                if (cleanedDesc.isNotEmpty()) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .animateContentSize(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        BasicText(
                                            text = cleanedDesc,
                                            style = AmTheme.typography.subhead.copy(
                                                color = colors.labelSecondary,
                                                textAlign = TextAlign.Center,
                                            ),
                                            maxLines = if (descriptionExpanded) Int.MAX_VALUE else 3,
                                            overflow = TextOverflow.Ellipsis,
                                            onTextLayout = { result ->
                                                if (!descriptionExpanded && result.hasVisualOverflow) {
                                                    descriptionHasOverflow = true
                                                }
                                            },
                                        )
                                        if (descriptionHasOverflow || descriptionExpanded) {
                                            val toggleInteraction = remember { MutableInteractionSource() }
                                            Text(
                                                text = stringResource(
                                                    if (descriptionExpanded) R.string.bm_collapse else R.string.bm_expand,
                                                ),
                                                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                                color = colors.brandText,
                                                modifier = Modifier
                                                    .padding(top = 4.dp)
                                                    .clip(AmHardwareShapes.Capsule)
                                                    .clickable(
                                                        interactionSource = toggleInteraction,
                                                        indication = null,
                                                    ) {
                                                        descriptionExpanded = !descriptionExpanded
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                                                    .testTag("podcast_desc_toggle"),
                                            )
                                        }
                                    }
                                }

                                val baseTonal = weiloMochiButtonColors(style = MochiButtonStyle.Tonal)
                                val subscribeColors = remember(
                                    baseTonal,
                                    colors.brandContainer,
                                    colors.brandText,
                                    colors.brandPrimary,
                                ) {
                                    baseTonal.copy(
                                        container = colors.brandContainer,
                                        content = colors.brandText,
                                        glow = colors.brandPrimary.copy(alpha = 0.22f),
                                    )
                                }
                                val actionEnabled = episodes.isNotEmpty()
                                val primaryCtaLabel = if (inProgressResumeIndex >= 0) {
                                    stringResource(R.string.podcast_continue_listening)
                                } else {
                                    stringResource(R.string.podcast_play_latest)
                                }
                                WeiloMochiButtonGroup(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp),
                                    spacing = 12.dp,
                                ) {
                                    WeiloMochiButton(
                                        onClick = {
                                            haptics.tick()
                                            if (
                                                inProgressResumeIndex < 0 &&
                                                sortOrder == PodcastEpisodeSortOrder.OLDEST_FIRST &&
                                                hasMoreEpisodes &&
                                                onPlayLatestEpisode != null
                                            ) {
                                                onPlayLatestEpisode(podcast)
                                            } else {
                                                val targetIndex = when {
                                                    inProgressResumeIndex >= 0 -> inProgressResumeIndex
                                                    sortOrder == PodcastEpisodeSortOrder.OLDEST_FIRST -> episodes.lastIndex
                                                    else -> 0
                                                }.coerceIn(0, episodes.lastIndex)
                                                onPlayEpisodes(podcast, episodes, targetIndex)
                                            }
                                        },
                                        enabled = actionEnabled,
                                        style = MochiButtonStyle.Filled,
                                        yieldToScroll = true,
                                        minHeight = 48.dp,
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("podcast_detail_primary_play")
                                            .semantics { contentDescription = primaryCtaLabel },
                                    ) {
                                        val playInk = if (actionEnabled) colors.onBrandPrimary else colors.labelTertiary
                                        Image(
                                            painter = rememberVectorPainter(AmIcons.Play),
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(playInk),
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = primaryCtaLabel,
                                            style = AmTheme.typography.headline,
                                            color = playInk,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }

                                    if (showSubscribeAction && onToggleSubscribe != null) {
                                        val subscribeLabel = stringResource(
                                            if (isSubscribed) {
                                                R.string.podcast_subscribed
                                            } else {
                                                R.string.podcast_subscribe
                                            },
                                        )
                                        WeiloMochiButton(
                                            onClick = {
                                                haptics.tick()
                                                onToggleSubscribe(podcast)
                                            },
                                            style = MochiButtonStyle.Tonal,
                                            colors = subscribeColors,
                                            yieldToScroll = true,
                                            minHeight = 48.dp,
                                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("podcast_detail_subscribe_btn")
                                                .semantics { contentDescription = subscribeLabel },
                                        ) {
                                            Image(
                                                painter = rememberVectorPainter(
                                                    if (isSubscribed) AmIcons.StarFilled else AmIcons.StarOutline,
                                                ),
                                                contentDescription = null,
                                                colorFilter = ColorFilter.tint(colors.brandText),
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = subscribeLabel,
                                                style = AmTheme.typography.headline,
                                                color = colors.brandText,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Episode list header with count + Mochi sort order toggle
                        item(key = "podcast_episodes_header") {
                            val totalDisplayed = maxOf(
                                podcastDetail?.totalEpisodeCount ?: 0,
                                podcast.episodeCount,
                                episodes.size,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = PODCAST_CONTENT_HORIZONTAL_PADDING,
                                        end = PODCAST_CONTENT_HORIZONTAL_PADDING,
                                        top = 6.dp,
                                        bottom = 10.dp,
                                    ),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.podcast_episodes_count, totalDisplayed),
                                    style = AmTheme.typography.headline.tabularNumbers,
                                    color = colors.labelPrimary,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    WeiloMochiChip(
                                        label = stringResource(R.string.podcast_sort_newest),
                                        selected = sortOrder == PodcastEpisodeSortOrder.NEWEST_FIRST,
                                        onClick = {
                                            if (sortOrder != PodcastEpisodeSortOrder.NEWEST_FIRST) {
                                                haptics.tick()
                                                onSelectSortOrder(PodcastEpisodeSortOrder.NEWEST_FIRST)
                                            }
                                        },
                                        modifier = Modifier.testTag("podcast_sort_newest"),
                                    )
                                    WeiloMochiChip(
                                        label = stringResource(R.string.podcast_sort_oldest),
                                        selected = sortOrder == PodcastEpisodeSortOrder.OLDEST_FIRST,
                                        onClick = {
                                            if (sortOrder != PodcastEpisodeSortOrder.OLDEST_FIRST) {
                                                haptics.tick()
                                                onSelectSortOrder(PodcastEpisodeSortOrder.OLDEST_FIRST)
                                            }
                                        },
                                        modifier = Modifier.testTag("podcast_sort_oldest"),
                                    )
                                }
                            }
                            AmHairlineDivider(
                                startIndent = PODCAST_CONTENT_HORIZONTAL_PADDING,
                                endIndent = PODCAST_CONTENT_HORIZONTAL_PADDING,
                            )
                        }
                    }

                    if (isLoading && episodes.isEmpty()) {
                        item(key = "podcast_loading") {
                            WeiloMochiTrackListSkeleton(
                                loading = true,
                                rowCount = 6,
                                showRankSlot = false,
                                showArtwork = true,
                                artworkSize = 48.dp,
                                artworkShape = AmShapes.ArtworkThumb,
                                showSubtitle = true,
                                showTrailingActionSlot = true,
                                rowMinHeight = 72.dp,
                                horizontalPadding = PODCAST_CONTENT_HORIZONTAL_PADDING,
                                verticalRowPadding = 10.dp,
                                itemSpacing = 12.dp,
                                dividerStartIndent = PODCAST_CONTENT_HORIZONTAL_PADDING + 60.dp,
                                dividerEndIndent = PODCAST_CONTENT_HORIZONTAL_PADDING,
                            )
                        }
                    } else if (!errorMessage.isNullOrBlank() && episodes.isEmpty()) {
                        item(key = "podcast_error") {
                            MochiEmptyState(
                                title = stringResource(R.string.podcast_detail_load_failed),
                                message = errorMessage,
                                icon = {
                                    WeiloMochiIcon(
                                        spec = WeiloMochiIcons.AlertCircle,
                                        size = 36.dp,
                                        tint = colors.labelTertiary,
                                    )
                                },
                                action = {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (errorRemediation != null && onOpenPluginAuth != null) {
                                            val remediationLabel = when (errorRemediation) {
                                                PluginErrorRemediation.SIGN_IN ->
                                                    stringResource(R.string.plugin_error_action_sign_in)
                                                PluginErrorRemediation.CONFIGURE_VARS ->
                                                    stringResource(R.string.plugin_error_action_configure)
                                            }
                                            WeiloMochiButton(
                                                onClick = { onOpenPluginAuth(errorRemediation.toInitialAuthTab()) },
                                                style = MochiButtonStyle.Filled,
                                                modifier = Modifier.testTag("podcast_detail_remediate_btn"),
                                            ) {
                                                Text(
                                                    text = remediationLabel,
                                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                                    color = colors.onBrandPrimary,
                                                )
                                            }
                                        }
                                        if (onRetry != null) {
                                            WeiloMochiButton(
                                                onClick = onRetry,
                                                style = MochiButtonStyle.Tonal,
                                                modifier = Modifier.testTag("podcast_detail_retry_btn"),
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.plugin_home_retry),
                                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                                    color = colors.brandText,
                                                )
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 32.dp),
                            )
                        }
                    } else if (episodes.isEmpty()) {
                        item(key = "podcast_empty") {
                            MochiEmptyState(
                                title = stringResource(R.string.bm_podcast_no_episodes_title),
                                message = stringResource(R.string.bm_podcast_no_episodes_message),
                                icon = {
                                    WeiloMochiIcon(
                                        spec = PluginAndPodcastIcons.Podcast,
                                        selected = false,
                                        size = 40.dp,
                                    )
                                },
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 32.dp),
                            )
                        }
                    } else {
                        itemsIndexed(
                            items = episodes,
                            key = { idx, ep -> "podcast_ep_${idx}_${ep.id}" },
                            contentType = { _, _ -> "podcast_episode_row" },
                        ) { index, episode ->
                            val rowContext = LocalContext.current
                            val isCurrent = episode.id == currentPlayingSongId
                            val resume = findEpisodeResumeProgress(episode, episodeResumeMap)
                            val resumeFraction = computeEpisodeResumeFraction(episode, resume)
                            val remainingLabel = formatEpisodeRemainingLabel(episode, resume, context = rowContext)
                            val epMeta = episode.podcastEpisodeMeta
                            val episodeCoverRequest = SubsonicCoverRequest.from(episode, CoverArtTier.THUMBNAIL_240)
                                ?: podcast?.let { SubsonicCoverRequest.fromPodcast(it, CoverArtTier.THUMBNAIL_240) }
                            val openEpisodeMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
                                contextMenu?.showSongMenu(
                                    song = episode,
                                    anchorYFraction = anchorY,
                                    anchorBoundsInRoot = anchorBounds,
                                    isDarkSurface = colors.isDark,
                                    backdrop = appMenuBackdrop,
                                    accentColor = colors.brandPrimary,
                                    onPlayNext = onPlayNext,
                                    onPlayLater = onPlayLater,
                                    showQueueActions = true,
                                    onToggleStar = onToggleStar,
                                    onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                    onGoToPodcast = songActions::goToPodcast,
                                    onGoToArtists = onGoToArtists,
                                    onShowMediaInfo = onShowMediaInfo,
                                )
                            }

                            Column(modifier = Modifier.fillMaxWidth()) {
                                TrackSwipeActionRow(
                                    itemKey = "podcast_ep_${index}_${episode.id}",
                                    song = episode,
                                    onPlayNext = { onPlayNext(episode) },
                                    onPlayLater = { onPlayLater(episode) },
                                    onToggleFavorite = { onToggleStar(episode) },
                                    onAddToPlaylist = { playlistActions.add(listOf(episode)) },
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(colors.bgCanvas)
                                            .testTag("podcast_episode_row_${episode.id}")
                                            .weiloTrackRowPressFeedback()
                                            .amContextMenuAnchorTrigger(
                                                onTap = {
                                                    podcast?.let { p -> onPlayEpisodes(p, episodes, index) }
                                                },
                                                onOpenMenu = openEpisodeMenu,
                                            )
                                            .padding(
                                                start = PODCAST_CONTENT_HORIZONTAL_PADDING,
                                                end = 8.dp,
                                                top = 10.dp,
                                                bottom = 10.dp,
                                            ),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        if (episodeCoverRequest != null) {
                                            AmCoverArtwork(
                                                request = episodeCoverRequest,
                                                contentDescription = episode.title,
                                                shape = AmShapes.ArtworkThumb,
                                                deferColdLoad = isNavTransitioning,
                                                modifier = Modifier.size(48.dp),
                                            )
                                        } else {
                                            val serial = epMeta?.episodeNumber?.takeIf { it > 0 } ?: (index + 1)
                                            Box(
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .clip(AmShapes.ArtworkThumb)
                                                    .background(colors.surfaceElevated, AmShapes.ArtworkThumb),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = "#$serial",
                                                    style = AmTheme.typography.caption1.tabularNumbers.copy(
                                                        fontWeight = FontWeight.SemiBold,
                                                    ),
                                                    color = colors.labelSecondary,
                                                )
                                            }
                                        }

                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            Text(
                                                text = episode.title,
                                                style = AmTheme.typography.body.copy(
                                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                                ),
                                                color = if (isCurrent) colors.brandText else colors.labelPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )

                                            val completedLabel = stringResource(R.string.bm_podcast_completed)
                                            val metaParts = buildList {
                                                epMeta?.episodeNumber?.takeIf { it > 0 }?.let { add("#$it") }
                                                val baseMeta = formatEpisodeMetaLine(
                                                    episode = episode,
                                                    includePodcastTitle = false,
                                                    context = rowContext,
                                                )
                                                if (baseMeta.isNotEmpty()) add(baseMeta)
                                                if (resume?.completed == true) {
                                                    add(completedLabel)
                                                }
                                            }.joinToString(" · ")
                                            if (metaParts.isNotEmpty()) {
                                                Text(
                                                    text = metaParts,
                                                    style = AmTheme.typography.caption1.tabularNumbers,
                                                    color = colors.labelSecondary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }

                                            val snippet = epMeta?.episodeDescription?.trim().orEmpty()
                                            if (snippet.isNotEmpty()) {
                                                Text(
                                                    text = snippet,
                                                    style = AmTheme.typography.caption1,
                                                    color = colors.labelTertiary,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }

                                            if (resumeFraction != null && resumeFraction > 0f) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(top = 2.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    WeiloMochiProgressBar(
                                                        progress = resumeFraction,
                                                        height = 3.dp,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    if (!remainingLabel.isNullOrBlank()) {
                                                        Text(
                                                            text = remainingLabel,
                                                            style = AmTheme.typography.badgeMicro.tabularNumbers,
                                                            color = colors.brandText,
                                                            maxLines = 1,
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        if (isCurrent) {
                                            AmNowPlayingEqualizerBars(isPlaying = isPlaying)
                                        }

                                        AmTrackMoreButton(
                                            tint = colors.labelTertiary,
                                            onOpenMenu = openEpisodeMenu,
                                            testTag = "podcast_episode_more_${episode.id}",
                                        )
                                    }
                                }
                                if (index < episodes.lastIndex) {
                                    AmHairlineDivider(
                                        startIndent = PODCAST_CONTENT_HORIZONTAL_PADDING + 60.dp,
                                        endIndent = PODCAST_CONTENT_HORIZONTAL_PADDING,
                                    )
                                }
                            }
                        }

                        item(key = "podcast_episodes_footer") {
                            val baseTonal = weiloMochiButtonColors(style = MochiButtonStyle.Tonal)
                            val footerButtonColors = remember(baseTonal, colors.brandContainer, colors.brandText) {
                                baseTonal.copy(
                                    container = colors.brandContainer,
                                    content = colors.brandText,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = PODCAST_CONTENT_HORIZONTAL_PADDING, vertical = 18.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                when {
                                    isLoadingMoreEpisodes -> {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            WeiloMochiActivityIndicator(size = 18.dp, color = colors.labelSecondary)
                                            Text(
                                                text = stringResource(R.string.podcast_episodes_loading_more),
                                                style = AmTheme.typography.caption1,
                                                color = colors.labelSecondary,
                                            )
                                        }
                                    }

                                    hasMoreEpisodes && onLoadMoreEpisodes != null -> {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            if (!loadMoreEpisodesError.isNullOrBlank()) {
                                                Text(
                                                    text = loadMoreEpisodesError,
                                                    style = AmTheme.typography.caption1.copy(
                                                        textAlign = TextAlign.Center,
                                                    ),
                                                    color = colors.labelSecondary,
                                                )
                                            }
                                            WeiloMochiButton(
                                                onClick = onLoadMoreEpisodes,
                                                style = MochiButtonStyle.Tonal,
                                                colors = footerButtonColors,
                                                yieldToScroll = true,
                                                minHeight = 40.dp,
                                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                                                modifier = Modifier.testTag("podcast_load_more_episodes_btn"),
                                            ) {
                                                Text(
                                                    text = stringResource(
                                                        if (!loadMoreEpisodesError.isNullOrBlank()) {
                                                            R.string.playlist_songs_retry_load_more
                                                        } else {
                                                            R.string.podcast_episodes_load_more
                                                        },
                                                    ),
                                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                                    color = colors.brandText,
                                                )
                                            }
                                        }
                                    }

                                    else -> {
                                        Text(
                                            text = stringResource(R.string.podcast_episodes_all_loaded, episodes.size),
                                            style = AmTheme.typography.caption1.tabularNumbers,
                                            color = colors.labelSecondary,
                                            modifier = Modifier.testTag("podcast_all_loaded_caption"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val moreOptionsDesc = stringResource(R.string.bm_more_options)
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .then(
                        if (isHostedInAlbumZoom) {
                            Modifier.graphicsLayer {
                                alpha = topChromeAlphaProvider?.invoke()?.coerceIn(0f, 1f) ?: 1f
                            }
                        } else {
                            Modifier.albumZoomSourceTopChrome(podcastTopChromeKey)
                        },
                    ),
            ) {
                AmTopProgressiveScrim(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(topChromeClearance + AmTopChromeMetrics.ProgressiveScrimOverhang),
                    baseColor = colors.bgCanvas,
                    backdrop = scrollBackdrop,
                    enableProgressiveBlur = topBarBackdropEnabled,
                )

                DetailCornerTopBar(
                    modifier = Modifier.align(Alignment.TopCenter),
                ) {
                    DetailCornerBackButton(
                        onClick = onBack,
                        spec = cornerGlassSpec,
                        iconTint = cornerGlassSpec.iconTint,
                        backdrop = scrollBackdrop,
                        glassTier = glassTier,
                        canSampleBackdrop = { topBarBackdropEnabled },
                        contentDescription = stringResource(R.string.bm_back),
                        testTag = "podcast_detail_back",
                        modifier = Modifier.align(Alignment.CenterStart),
                    )
                    Text(
                        text = podcast?.title ?: stringResource(R.string.podcast_title),
                        style = AmTheme.typography.navInlineTitle.copy(
                            textAlign = TextAlign.Center,
                        ),
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth(0.54f)
                            .graphicsLayer {
                                alpha = (1f - collapseState.largeTitleAlpha()).coerceIn(0f, 1f)
                            },
                    )
                    if (podcast != null) {
                        DetailCornerMoreButton(
                            spec = cornerGlassSpec,
                            iconTint = cornerGlassSpec.iconTint,
                            backdrop = scrollBackdrop,
                            glassTier = glassTier,
                            canSampleBackdrop = { topBarBackdropEnabled },
                            contentDescription = moreOptionsDesc,
                            anchorId = PODCAST_DETAIL_MORE_ANCHOR_ID,
                            testTag = "podcast_detail_more",
                            onOpenMenu = { anchorY, anchorBounds ->
                                contextMenu?.showPodcastMenu(
                                    podcast = podcast,
                                    anchorYFraction = anchorY,
                                    anchorBoundsInRoot = anchorBounds,
                                    anchorId = PODCAST_DETAIL_MORE_ANCHOR_ID,
                                    isDarkSurface = colors.isDark,
                                    backdrop = appMenuBackdrop,
                                    accentColor = colors.brandPrimary,
                                    onPlayLatest = { p ->
                                        if (
                                            sortOrder == PodcastEpisodeSortOrder.OLDEST_FIRST &&
                                            hasMoreEpisodes &&
                                            onPlayLatestEpisode != null
                                        ) {
                                            onPlayLatestEpisode(p)
                                        } else if (episodes.isNotEmpty()) {
                                            val idx = if (sortOrder == PodcastEpisodeSortOrder.OLDEST_FIRST) {
                                                episodes.lastIndex
                                            } else {
                                                0
                                            }
                                            onPlayEpisodes(p, episodes, idx)
                                        }
                                    },
                                    onOpenDetail = {},
                                    canToggleSubscribe = showSubscribeAction && onToggleSubscribe != null,
                                    isSubscribed = isSubscribed,
                                    onToggleSubscribe = onToggleSubscribe,
                                )
                            },
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                }
            }
        }
    }
}
