package com.amplayer.navidrome.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTrackListSkeleton
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginSearchTopTab
import com.amplayer.navidrome.ui.plugin.PluginSearchUiState
import com.amplayer.navidrome.ui.plugin.resolvePluginSearchTopTabs
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.Text

internal fun LazyListScope.pluginActiveSearchItems(
    colors: AmColors,
    activeServer: ServerConfig,
    searchQuery: String,
    pluginSearchState: PluginSearchUiState,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    dismissKeyboard: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onCommitSearch: (String) -> Unit,
    onSelectPluginSearchType: (PluginSearchType) -> Unit,
    onSelectPluginCustomSearchTab: (String) -> Unit,
    onLoadMorePluginSearch: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onPlaySong: (Song) -> Unit,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onOpenPodcast: (Podcast) -> Unit,
    onPlayPodcastEpisode: (Song) -> Unit,
    onPlayPodcastLatest: (Podcast) -> Unit,
    canToggleSubscribePodcast: (Podcast) -> Boolean,
    isPodcastSubscribed: (Podcast) -> Boolean,
    onToggleSubscribePodcast: ((Podcast) -> Unit)?,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)?,
) {
    val topTabs = resolvePluginSearchTopTabs(
        supportedTypes = pluginSearchState.supportedTypes,
        customTabs = pluginSearchState.customTabs,
    )
    val activeCustomTab = pluginSearchState.activeCustomTab
    val isPodcastGroupActive = activeCustomTab == null &&
        (pluginSearchState.activeType == PluginSearchType.PODCAST ||
            pluginSearchState.activeType == PluginSearchType.PODCAST_EPISODE)
    val selectedTopTabIndex = when {
        activeCustomTab != null -> topTabs.indexOfFirst {
            it is PluginSearchTopTab.Custom && it.tab.id == activeCustomTab.id
        }
        isPodcastGroupActive -> topTabs.indexOfFirst { it is PluginSearchTopTab.PodcastGroup }
        else -> topTabs.indexOfFirst {
            it is PluginSearchTopTab.BuiltIn && it.type == pluginSearchState.activeType
        }
    }.coerceAtLeast(0)

    val activeDisplayItemType: PluginItemType = when {
        activeCustomTab != null -> activeCustomTab.itemType
        else -> when (pluginSearchState.activeType) {
            PluginSearchType.SONG -> PluginItemType.SONG
            PluginSearchType.ALBUM -> PluginItemType.ALBUM
            PluginSearchType.ARTIST -> PluginItemType.ARTIST
            PluginSearchType.PLAYLIST -> PluginItemType.PLAYLIST
            PluginSearchType.PODCAST -> PluginItemType.PODCAST
            PluginSearchType.PODCAST_EPISODE -> PluginItemType.PODCAST_EPISODE
        }
    }

    item(key = "plugin_search_meta_row", contentType = "search_meta") {
        val pluginSourceLabel = stringResource(R.string.search_source_plugin)
        val statusLabel = if (pluginSearchState.isLoadingInitial || pluginSearchState.isLoadingMore) {
            stringResource(R.string.bm_search_searching)
        } else {
            pluginSourceLabel
        }
        SearchSourceMetaRow(
            sourceName = activeServer.name,
            statusLabel = statusLabel,
        )
    }

    item(key = "plugin_search_filters", contentType = "search_filters") {
        val songsTabLabel = stringResource(R.string.bm_search_scope_songs)
        val albumsTabLabel = stringResource(R.string.bm_search_scope_albums)
        val artistsTabLabel = stringResource(R.string.bm_search_scope_artists)
        val playlistsTabLabel = stringResource(R.string.search_scope_playlists)
        val podcastsTabLabel = stringResource(R.string.search_scope_podcasts)
        val tabLabels = remember(topTabs, songsTabLabel, albumsTabLabel, artistsTabLabel, playlistsTabLabel, podcastsTabLabel) {
            topTabs.map { tab ->
                when (tab) {
                    is PluginSearchTopTab.BuiltIn -> when (tab.type) {
                        PluginSearchType.SONG -> songsTabLabel
                        PluginSearchType.ALBUM -> albumsTabLabel
                        PluginSearchType.ARTIST -> artistsTabLabel
                        PluginSearchType.PLAYLIST -> playlistsTabLabel
                        PluginSearchType.PODCAST,
                        PluginSearchType.PODCAST_EPISODE,
                        -> podcastsTabLabel
                    }
                    PluginSearchTopTab.PodcastGroup -> podcastsTabLabel
                    is PluginSearchTopTab.Custom -> tab.tab.title
                }
            }
        }
        val handleSelectTopTab: (PluginSearchTopTab) -> Unit = { tab ->
            when (tab) {
                is PluginSearchTopTab.BuiltIn -> onSelectPluginSearchType(tab.type)
                PluginSearchTopTab.PodcastGroup -> {
                    val target = when {
                        pluginSearchState.activeType == PluginSearchType.PODCAST_EPISODE &&
                            pluginSearchState.supportsPodcastEpisodes -> PluginSearchType.PODCAST_EPISODE
                        pluginSearchState.supportsPodcastShows -> PluginSearchType.PODCAST
                        else -> PluginSearchType.PODCAST_EPISODE
                    }
                    onSelectPluginSearchType(target)
                }
                is PluginSearchTopTab.Custom -> onSelectPluginCustomSearchTab(tab.tab.id)
            }
        }
        val tabsAutoMod = topTabs.indices.fold(Modifier as Modifier) { acc, idx ->
            val tab = topTabs[idx]
            acc.automationTarget("plugin.search.tab", AutomationTargetType.BUTTON, label = tabLabels[idx], dataId = tab.testTagSuffix, entryId = tab.testTagSuffix, selected = idx == selectedTopTabIndex, onClick = { handleSelectTopTab(tab) })
        }
        if (topTabs.size <= 5) {
            WeiloMochiSegmentedControl(
                items = tabLabels, selectedIndex = selectedTopTabIndex, onSelect = { idx -> topTabs.getOrNull(idx)?.let(handleSelectTopTab) },
                height = 34.dp, optionTestTag = { idx -> "plugin_search_tab_${topTabs[idx].testTagSuffix}" },
                modifier = Modifier.fillMaxWidth().then(tabsAutoMod).padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
            )
        } else {
            WeiloMochiChipGroup(wrap = false, contentPadding = PaddingValues(horizontal = 20.dp), spacing = 8.dp, modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("plugin_search_scrollable_tabs")) {
                topTabs.forEachIndexed { idx, tab ->
                    WeiloMochiChip(
                        label = tabLabels[idx], selected = idx == selectedTopTabIndex, onClick = { handleSelectTopTab(tab) },
                        modifier = Modifier.testTag("plugin_search_tab_${tab.testTagSuffix}")
                            .automationTarget("plugin.search.tab", AutomationTargetType.BUTTON, label = tabLabels[idx], dataId = tab.testTagSuffix, entryId = tab.testTagSuffix, selected = idx == selectedTopTabIndex, onClick = { handleSelectTopTab(tab) }),
                    )
                }
            }
        }
    }

    if (isPodcastGroupActive && pluginSearchState.supportsBothPodcastSubModes) {
        item(key = "plugin_search_podcast_submode", contentType = "search_subfilters") {
            WeiloMochiChipGroup(
                wrap = false,
                contentPadding = PaddingValues(horizontal = 20.dp),
                spacing = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 6.dp)
                    .testTag("plugin_search_podcast_submode_row"),
            ) {
                WeiloMochiChip(
                    label = stringResource(R.string.search_podcast_shows),
                    selected = pluginSearchState.activeType == PluginSearchType.PODCAST,
                    onClick = { onSelectPluginSearchType(PluginSearchType.PODCAST) },
                    modifier = Modifier.testTag("plugin_podcast_submode_shows"),
                )
                WeiloMochiChip(
                    label = stringResource(R.string.search_podcast_episodes),
                    selected = pluginSearchState.activeType == PluginSearchType.PODCAST_EPISODE,
                    onClick = { onSelectPluginSearchType(PluginSearchType.PODCAST_EPISODE) },
                    modifier = Modifier.testTag("plugin_podcast_submode_episodes"),
                )
            }
        }
    }

    val suggestions = pluginSearchState.displayedSuggestions
    if (pluginSearchState.supportsSuggestions && suggestions.isNotEmpty()) {
        item(key = "plugin_search_suggestions", contentType = "search_suggestions") {
            WeiloMochiChipGroup(
                wrap = false,
                contentPadding = PaddingValues(horizontal = 20.dp),
                spacing = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 6.dp)
                    .testTag("plugin_search_suggestions_row"),
            ) {
                suggestions.forEachIndexed { idx, suggestion ->
                    WeiloMochiChip(
                        label = suggestion,
                        selected = false,
                        leadingIcon = {
                            WeiloMochiIcon(
                                spec = WeiloMochiIcons.Search,
                                size = 13.dp,
                                tint = colors.labelSecondary,
                            )
                        },
                        onClick = {
                            onSearchQueryChange(suggestion)
                            onCommitSearch(suggestion)
                            dismissKeyboard()
                        },
                        modifier = Modifier.testTag("plugin_search_suggestion_$idx"),
                    )
                }
            }
        }
    }

    if (pluginSearchState.isLoadingInitial && pluginSearchState.isCurrentTabEmpty()) {
        item(key = "plugin_search_loading", contentType = "search_status") {
            WeiloMochiTrackListSkeleton(
                loading = true,
                rowCount = 6,
                showRankSlot = false,
                showArtwork = true,
                artworkSize = 46.dp,
                artworkShape = if (activeDisplayItemType == PluginItemType.ARTIST) CircleShape else AmShapes.ArtworkThumb,
                firstRowCircularArtwork = false,
                showSubtitle = true,
                showTrailingActionSlot = false,
                rowMinHeight = 62.dp,
                horizontalPadding = 20.dp,
                verticalRowPadding = 8.dp,
                itemSpacing = 12.dp,
                dividerStartIndent = 78.dp,
            )
        }
    } else if (pluginSearchState.errorMessage != null && pluginSearchState.isCurrentTabEmpty()) {
        item(key = "plugin_search_error", contentType = "search_status") {
            MochiEmptyState(
                title = stringResource(R.string.search_source_plugin),
                message = pluginSearchState.errorMessage,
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
                        val remediation = pluginSearchState.errorRemediation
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
                                modifier = Modifier.testTag("plugin_search_remediate_btn"),
                            ) {
                                Text(
                                    text = actionLabel,
                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onBrandPrimary,
                                )
                            }
                        }
                        WeiloMochiButton(
                            onClick = {
                                if (activeCustomTab != null) {
                                    onSelectPluginCustomSearchTab(activeCustomTab.id)
                                } else {
                                    onSelectPluginSearchType(pluginSearchState.activeType)
                                }
                            },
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
                modifier = Modifier.padding(top = 24.dp),
            )
        }
    } else if (pluginSearchState.hasLoadedCurrentTab() && pluginSearchState.isCurrentTabEmpty()) {
        item(key = "plugin_search_empty", contentType = "search_status") {
            Text(
                text = stringResource(R.string.bm_search_no_results, pluginSearchState.query.ifBlank { searchQuery }),
                style = AmTheme.typography.subhead,
                color = colors.labelSecondary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
            )
        }
    } else {
        val customTabResult = activeCustomTab?.let { pluginSearchState.customTabResults[it.id] }
        val keyPrefix = activeCustomTab?.let { "psr_ct_${it.id}" } ?: "psr"
        val songsForTab = if (activeCustomTab != null) customTabResult?.songs.orEmpty() else pluginSearchState.songs
        val episodesForTab = if (activeCustomTab != null) customTabResult?.songs.orEmpty() else pluginSearchState.podcastEpisodes
        val albumsForTab = if (activeCustomTab != null) customTabResult?.albums.orEmpty() else pluginSearchState.albums
        val artistsForTab = if (activeCustomTab != null) customTabResult?.artists.orEmpty() else pluginSearchState.artists
        val playlistsForTab = if (activeCustomTab != null) customTabResult?.playlists.orEmpty() else pluginSearchState.playlists
        val podcastsForTab = if (activeCustomTab != null) customTabResult?.podcasts.orEmpty() else pluginSearchState.podcasts

        when (activeDisplayItemType) {
            PluginItemType.SONG -> pluginSearchSongItems(
                songs = songsForTab,
                keyPrefix = "${keyPrefix}_sg",
                currentPlayingSongId = currentPlayingSongId,
                isPlaying = isPlaying,
                onTapSong = { song ->
                    dismissKeyboard()
                    onCommitSearch(searchQuery)
                    onPlaySong(song)
                },
                onPlayNextSong = onPlayNextSong,
                onPlayLaterSong = onPlayLaterSong,
                onDismissKeyboard = dismissKeyboard,
            )

            PluginItemType.PODCAST_EPISODE -> pluginSearchPodcastEpisodeItems(
                episodes = episodesForTab,
                keyPrefix = "${keyPrefix}_pe",
                currentPlayingSongId = currentPlayingSongId,
                isPlaying = isPlaying,
                onTapEpisode = { episode ->
                    dismissKeyboard()
                    onCommitSearch(searchQuery)
                    onPlayPodcastEpisode(episode)
                },
                onPlayNextSong = onPlayNextSong,
                onPlayLaterSong = onPlayLaterSong,
                onDismissKeyboard = dismissKeyboard,
            )

            PluginItemType.ALBUM -> pluginSearchAlbumItems(
                albums = albumsForTab,
                keyPrefix = "${keyPrefix}_al",
                onOpenAlbum = { album ->
                    dismissKeyboard()
                    onCommitSearch(searchQuery)
                    onOpenAlbum(album)
                },
                onPlayAlbumQuick = onPlayAlbumQuick,
                onDismissKeyboard = dismissKeyboard,
            )

            PluginItemType.ARTIST -> pluginSearchArtistItems(
                artists = artistsForTab,
                keyPrefix = "${keyPrefix}_ar",
                onOpenArtist = { artist ->
                    dismissKeyboard()
                    onCommitSearch(searchQuery)
                    onOpenArtist(artist)
                },
            )

            PluginItemType.PLAYLIST -> pluginSearchPlaylistItems(
                playlists = playlistsForTab,
                keyPrefix = "${keyPrefix}_pl",
                onOpenPlaylist = { playlist ->
                    dismissKeyboard()
                    onCommitSearch(searchQuery)
                    onOpenPlaylist(playlist)
                },
            )

            PluginItemType.PODCAST -> pluginSearchPodcastItems(
                podcasts = podcastsForTab,
                keyPrefix = "${keyPrefix}_pc",
                onOpenPodcast = { podcast ->
                    dismissKeyboard()
                    onCommitSearch(searchQuery)
                    onOpenPodcast(podcast)
                },
                onPlayPodcastLatest = { podcast ->
                    dismissKeyboard()
                    onCommitSearch(searchQuery)
                    onPlayPodcastLatest(podcast)
                },
                canToggleSubscribePodcast = canToggleSubscribePodcast,
                isPodcastSubscribed = isPodcastSubscribed,
                onToggleSubscribePodcast = onToggleSubscribePodcast,
                onBeforeOpenPodcast = {
                    dismissKeyboard()
                    onCommitSearch(searchQuery)
                },
            )
        }

        if (!pluginSearchState.isCurrentTabEmpty()) {
            item(key = "plugin_search_pagination_footer", contentType = "search_pagination_footer") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        pluginSearchState.isLoadingMore -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                WeiloMochiActivityIndicator(size = 18.dp, color = colors.labelSecondary)
                                Text(
                                    text = stringResource(R.string.search_loading_more),
                                    style = AmTheme.typography.caption1,
                                    color = colors.labelSecondary,
                                )
                            }
                        }

                        !pluginSearchState.isCurrentTabEnd() -> {
                            WeiloMochiButton(
                                onClick = onLoadMorePluginSearch,
                                style = MochiButtonStyle.Tonal,
                                modifier = Modifier.testTag("plugin_search_load_more"),
                            ) {
                                Text(
                                    text = stringResource(R.string.search_load_more),
                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.brandText,
                                )
                            }
                        }

                        else -> {
                            Text(
                                text = stringResource(R.string.search_no_more_results),
                                style = AmTheme.typography.caption1,
                                color = colors.labelTertiary,
                            )
                        }
                    }
                }
            }
        }
    }
}
