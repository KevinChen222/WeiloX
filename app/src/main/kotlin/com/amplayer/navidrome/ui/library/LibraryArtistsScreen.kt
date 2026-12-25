package com.amplayer.navidrome.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.ui.LibrarySubPageLargeTitle
import com.amplayer.navidrome.ui.LibrarySubPageScaffold
import com.amplayer.navidrome.ui.buildLetterIndexMap
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandParentRoute
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.MochiCardExpandKey
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSource
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorBanner
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginLibrarySignInCard
import com.amplayer.navidrome.ui.resolveClosestIndex
import com.amplayer.navidrome.ui.showFavoriteArtistMenu
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiEmptyState

@Composable
internal fun LibraryArtistsScreen(
    artists: ImmutableList<Artist>,
    sortedArtists: ImmutableList<Artist> = artists,
    artistLetterIndexMap: ImmutableMap<Char, Int> = persistentMapOf(),
    onBack: () -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
    isPluginSource: Boolean = false,
    showPluginSignInPrompt: Boolean = false,
    isLoadingPluginArtists: Boolean = false,
    hasMorePluginArtists: Boolean = false,
    canUnfollowPluginArtist: Boolean = false,
    pluginErrorMessage: String? = null,
    pluginErrorRemediation: PluginErrorRemediation? = null,
    onRetryPluginArtists: (() -> Unit)? = null,
    onOpenPluginAuth: (() -> Unit)? = null,
    onOpenPluginAuthWithTab: ((PluginAuthTab?) -> Unit)? = onOpenPluginAuth?.let { fn -> { _ -> fn() } },
    onLoadMorePluginArtists: () -> Unit = {},
    onToggleFavoriteArtist: ((Artist) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val mochiCardRegistry = LocalMochiCardExpandRegistry.current
    val parentRoute = LocalMochiCardExpandParentRoute.current
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val scope = rememberCoroutineScope()
    val openArtistLabel = stringResource(R.string.favorites_action_open_artist)
    val unstarLabel = stringResource(R.string.favorites_action_unstar)
    val starLabel = stringResource(R.string.favorites_action_star)

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )
    val collapseState = rememberLargeTitleCollapseState(listState)
    RegisterAutomationScrollContainer("library.artists", listState = listState, collapseState = collapseState)

    LaunchedEffect(listState, isPluginSource, hasMorePluginArtists, isLoadingPluginArtists, artists.size) {
        if (!isPluginSource || !hasMorePluginArtists || isLoadingPluginArtists) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible to info.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (total > 0 && lastVisible >= total - 8) {
                onLoadMorePluginArtists()
            }
        }
    }

    val resolvedArtists = remember(sortedArtists, artists, artistLetterIndexMap) {
        if (artistLetterIndexMap.isNotEmpty() || artists.isEmpty()) {
            sortedArtists
        } else {
            artists.sortedBy { it.name.lowercase() }
        }
    }
    val resolvedLetterMap = remember(artistLetterIndexMap, resolvedArtists) {
        if (artistLetterIndexMap.isNotEmpty() || resolvedArtists.isEmpty()) {
            artistLetterIndexMap
        } else {
            buildLetterIndexMap(resolvedArtists.map { it.name }, headerOffset = 0)
        }
    }

    val artistsTitle = stringResource(R.string.bm_library_artists_title)
    LibrarySubPageScaffold(
        pageTitle = artistsTitle,
        testTag = "library_subpage_all_artists",
        collapseState = collapseState,
        onBack = onBack,
        handleSystemBack = handleSystemBack,
        showAzBar = !isPluginSource || resolvedArtists.isNotEmpty(),
        onSelectAzLetter = { letter ->
            val targetIdx = resolveClosestIndex(resolvedLetterMap, letter)
            if (targetIdx != null) {
                scope.launch { listState.scrollToItem(targetIdx + 1) }
            }
        },
        modifier = modifier,
    ) { contentPadding ->
        val artistNameStyle = AmTheme.typography.body.copy(color = colors.labelPrimary)
        val artistCountStyle = AmTheme.typography.caption1.tabularNumbers.copy(color = colors.labelSecondary)
        val monogramStyle = AmTheme.typography.headline.copy(color = colors.brandText)

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            item(key = "subpage_large_title") {
                LibrarySubPageLargeTitle(
                    title = artistsTitle,
                    collapseState = collapseState,
                    bottomPadding = 10.dp,
                )
            }
            when {
                isPluginSource && showPluginSignInPrompt && onOpenPluginAuth != null -> {
                    item(key = "plugin_artists_signin") {
                        PluginLibrarySignInCard(
                            onSignIn = onOpenPluginAuth,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }

                isPluginSource && isLoadingPluginArtists && resolvedArtists.isEmpty() -> {
                    item(key = "plugin_artists_loading") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            WeiloMochiActivityIndicator(
                                size = 24.dp,
                                color = colors.brandPrimary,
                            )
                        }
                    }
                }

                isPluginSource && pluginErrorMessage != null && resolvedArtists.isEmpty() -> {
                    item(key = "plugin_artists_error") {
                        PluginErrorBanner(
                            message = pluginErrorMessage,
                            remediation = pluginErrorRemediation,
                            onRetry = onRetryPluginArtists,
                            onOpenPluginAuth = onOpenPluginAuthWithTab,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }

                isPluginSource && resolvedArtists.isEmpty() -> {
                    item(key = "plugin_artists_empty") {
                        MochiEmptyState(
                            title = stringResource(R.string.plugin_library_empty_title),
                            message = stringResource(R.string.plugin_library_empty_body),
                            icon = {
                                WeiloMochiIcon(
                                    spec = WeiloMochiIcons.People,
                                    selected = false,
                                    size = 40.dp,
                                )
                            },
                            modifier = Modifier.padding(top = 24.dp),
                        )
                    }
                }

                else -> {
                    itemsIndexed(
                        items = resolvedArtists,
                        key = { _, a -> a.id },
                        contentType = { _, _ -> "artist_row" },
                    ) { index, artist ->
                        val rowInteractionSource = remember { MutableInteractionSource() }
                        val artistExpandKey = remember(artist.serverId, artist.id) {
                            MochiCardExpandKey.ArtistRow(artist.serverId, artist.id)
                        }
                        val artistSourceId = "library_artist_${artist.id}"
                        val openArtistWithExpand = {
                            mochiCardRegistry?.selectSourceForNextTransition(
                                key = artistExpandKey,
                                parentRoute = parentRoute,
                                sourceId = artistSourceId,
                            )
                            onOpenArtist(artist)
                        }
                        val rowActionModifier = if (
                            isPluginSource && canUnfollowPluginArtist && onToggleFavoriteArtist != null
                        ) {
                            Modifier.amContextMenuAnchorTrigger(
                                onTap = openArtistWithExpand,
                                onOpenMenu = { anchorY, anchorBounds ->
                                    contextMenu?.showFavoriteArtistMenu(
                                        artist = artist,
                                        activeTint = colors.brandPrimary,
                                        anchorYFraction = anchorY,
                                        anchorBoundsInRoot = anchorBounds,
                                        isDarkSurface = colors.isDark,
                                        backdrop = appMenuBackdrop,
                                        openLabel = openArtistLabel,
                                        unstarLabel = unstarLabel,
                                        starLabel = starLabel,
                                        onOpenArtist = { openArtistWithExpand() },
                                        onToggleFavorite = onToggleFavoriteArtist,
                                    )
                                },
                            )
                        } else {
                            Modifier.clickable(
                                interactionSource = rowInteractionSource,
                                indication = null,
                                onClick = openArtistWithExpand,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("artist_row_${artist.id}")
                                .mochiCardExpandSource(
                                    key = artistExpandKey,
                                    sourceId = artistSourceId,
                                    cornerRadius = 14.dp,
                                    containerColor = colors.bgCanvas,
                                )
                                .clip(AmHardwareShapes.ListThumb)
                                .weiloTrackRowPressFeedback(
                                    shape = AmHardwareShapes.ListThumb,
                                    interactionSource = rowInteractionSource,
                                )
                                .then(rowActionModifier)
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ArtistAvatarArtwork(
                                artist = artist,
                                tier = CoverArtTier.THUMBNAIL_240,
                                contentDescription = artist.name,
                                shape = CircleShape,
                                deferColdLoad = isNavTransitioning,
                                modifier = Modifier.size(46.dp),
                                placeholderContent = {
                                    BasicText(
                                        text = artist.name.take(1).uppercase(),
                                        style = monogramStyle,
                                    )
                                },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                BasicText(
                                    text = artist.name,
                                    style = artistNameStyle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!isPluginSource || artist.albumCount > 0) {
                                    BasicText(
                                        text = pluralStringResource(R.plurals.bm_albums_count_plural, artist.albumCount, artist.albumCount),
                                        style = artistCountStyle,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        if (index < resolvedArtists.lastIndex) {
                            AmHairlineDivider(startIndent = 58.dp)
                        }
                    }
                    if (isPluginSource && isLoadingPluginArtists) {
                        item(key = "plugin_artists_append_loading") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp),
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
    }
}
