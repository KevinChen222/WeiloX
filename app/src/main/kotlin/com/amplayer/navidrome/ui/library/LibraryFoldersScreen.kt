package com.amplayer.navidrome.ui.library

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.LocalDirectoryListing
import com.amplayer.navidrome.core.model.LocalDirectorySortOrder
import com.amplayer.navidrome.core.model.LocalFolderNodeSummary
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.DetailCornerPillButton
import com.amplayer.navidrome.ui.LibrarySubPageLargeTitle
import com.amplayer.navidrome.ui.LibrarySubPageScaffold
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.local.LocalFolderNavLocation
import com.amplayer.navidrome.ui.local.localFolderBrowserItems
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.RequestDockBackdropResampleOnChange
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.showSongMenu
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.Text

@Composable
internal fun LibraryMusicFoldersScreen(
    activeServer: ServerConfig?,
    musicFolders: ImmutableList<MusicFolder> = persistentListOf(),
    currentPlayingSongId: String? = null,
    isPlaying: Boolean = false,
    onBack: () -> Unit,
    onSelectMusicFolder: (String?) -> Unit = {},
    localFolders: ImmutableList<LocalFolderStats> = persistentListOf(),
    localDirectoryListing: LocalDirectoryListing = LocalDirectoryListing(null, "", persistentListOf(), persistentListOf()),
    localFolderLocation: LocalFolderNavLocation = LocalFolderNavLocation(),
    localDirectorySortMode: LocalDirectorySortOrder = LocalDirectorySortOrder.Default,
    onSelectLocalFolderLocation: (LocalFolderNavLocation) -> Unit = {},
    onEnterLocalFolder: ((LocalFolderNodeSummary) -> Unit)? = null,
    onSetLocalDirectorySortMode: (LocalDirectorySortOrder) -> Unit = {},
    onLocateCurrentPlayingInLocalFolders: () -> Unit = {},
    onPlayLocalDirectory: (Boolean) -> Unit = {},
    onPlayLocalSongsAtIndex: (List<Song>, Int) -> Unit = { _, _ -> },
    onOpenLocalSourceManagement: () -> Unit = {},
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    pageTitle: String? = null,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val isLocalFolder = activeServer?.isLocalFolder == true

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )
    RequestDockBackdropResampleOnChange(localFolderLocation, localDirectorySortMode)
    val collapseState = rememberLargeTitleCollapseState(listState)
    RegisterAutomationScrollContainer(
        containerId = if (isLocalFolder) "library.local_folder" else "library.folders",
        aliasId = if (isLocalFolder) "library.folders" else "library.local_folder",
        listState = listState,
        collapseState = collapseState,
    )

    val mergedLocalFolders = remember(isLocalFolder, activeServer?.primaryUrl, localFolders) {
        if (isLocalFolder && activeServer != null) {
            LocalFolderManifestCodec.mergeWithStats(
                rawPrimaryUrl = activeServer.primaryUrl,
                scannedStats = localFolders,
            ).toImmutableList()
        } else {
            persistentListOf()
        }
    }

    val foldersTitle = pageTitle?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.bm_library_folders_title)
    LibrarySubPageScaffold(
        pageTitle = foldersTitle,
        testTag = "library_subpage_music_folders",
        collapseState = collapseState,
        onBack = onBack,
        handleSystemBack = handleSystemBack,
        trailingTopBarAction = if (isLocalFolder) {
            { topBarBackdrop, canSampleBackdrop ->
                val cornerGlassSpec = remember(colors.isDark) {
                    resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
                }
                DetailCornerPillButton(
                    onClick = onOpenLocalSourceManagement,
                    spec = cornerGlassSpec,
                    backdrop = topBarBackdrop,
                    contentDescription = stringResource(R.string.local_browser_manage_sources),
                    testTag = "local_folder_manage_sources_button",
                    canSampleBackdrop = canSampleBackdrop,
                    modifier = Modifier.align(Alignment.CenterEnd),
                ) {
                    Text(
                        text = stringResource(R.string.local_browser_manage_sources),
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.brandPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else {
            null
        },
        modifier = modifier,
    ) { contentPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            item(key = "subpage_large_title") {
                LibrarySubPageLargeTitle(
                    title = foldersTitle,
                    collapseState = collapseState,
                    bottomPadding = 10.dp,
                )
            }
            if (isLocalFolder) {
                localFolderBrowserItems(
                    listing = localDirectoryListing,
                    location = localFolderLocation,
                    sortMode = localDirectorySortMode,
                    localFolders = mergedLocalFolders,
                    currentPlayingSongId = currentPlayingSongId,
                    isPlaying = isPlaying,
                    canLocatePlaying = currentPlayingSongId != null,
                    deferColdLoad = isNavTransitioning,
                    onSelectBreadcrumb = onSelectLocalFolderLocation,
                    onEnterFolder = { node ->
                        if (onEnterLocalFolder != null) {
                            onEnterLocalFolder(node)
                        } else {
                            onSelectLocalFolderLocation(
                                LocalFolderNavLocation(
                                    rootId = node.rootId,
                                    relativePath = node.relativePath,
                                ),
                            )
                        }
                    },
                    onToggleSortMode = onSetLocalDirectorySortMode,
                    onLocateCurrentPlaying = onLocateCurrentPlayingInLocalFolders,
                    onPlayCurrentDirectory = { onPlayLocalDirectory(false) },
                    onPlayDirectoryRecursive = { onPlayLocalDirectory(true) },
                    onPlaySongAtIndex = onPlayLocalSongsAtIndex,
                    onOpenSongMenu = { song, anchorY, anchorBounds ->
                        contextMenu?.showSongMenu(
                            song = song,
                            anchorYFraction = anchorY,
                            anchorBoundsInRoot = anchorBounds,
                            onPlaySingleSongOnly = songActions::playSingleSongOnly,
                            onPlayNext = songActions::playNext,
                            onPlayLater = songActions::playLater,
                            showQueueActions = true,
                            onToggleStar = songActions::toggleStar,
                            onAddToPlaylist = { playlistActions.add(listOf(it)) },
                            onGoToAlbum = songActions::goToAlbum,
                            onGoToArtists = songActions::goToArtists,
                            onShowMediaInfo = songActions::showMediaInfo,
                            onRateSong = songActions.rateSongCallbackFor(song),
                        )
                    },
                    onOpenSourceManagement = onOpenLocalSourceManagement,
                )
            } else {
                item(key = "folder_all") {
                    val allSelected = activeServer?.musicFolderId == null
                    val allInteractionSource = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clip(AmHardwareShapes.ListThumb)
                            .weiloTrackRowPressFeedback(
                                shape = AmHardwareShapes.ListThumb,
                                interactionSource = allInteractionSource,
                            )
                            .clickable(
                                interactionSource = allInteractionSource,
                                indication = null,
                            ) { onSelectMusicFolder(null) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.bm_library_all_folders),
                            style = AmTheme.typography.body.copy(
                                fontWeight = if (allSelected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (allSelected) colors.brandText else colors.labelPrimary,
                        )
                        if (allSelected) {
                            Image(
                                painter = rememberVectorPainter(WeiloMochiIcons.checkmark()),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.brandText),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    AmHairlineDivider()
                }
                items(items = musicFolders, key = { it.id }) { folder ->
                    val selected = activeServer?.musicFolderId == folder.id
                    val folderInteractionSource = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clip(AmHardwareShapes.ListThumb)
                            .weiloTrackRowPressFeedback(
                                shape = AmHardwareShapes.ListThumb,
                                interactionSource = folderInteractionSource,
                            )
                            .clickable(
                                interactionSource = folderInteractionSource,
                                indication = null,
                            ) { onSelectMusicFolder(folder.id) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = folder.name,
                            style = AmTheme.typography.body.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (selected) colors.brandText else colors.labelPrimary,
                        )
                        if (selected) {
                            Image(
                                painter = rememberVectorPainter(WeiloMochiIcons.checkmark()),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.brandText),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    AmHairlineDivider()
                }
            }
        }
    }
}
