package com.amplayer.navidrome.ui.local

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import ui.feice.mochi.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import ui.feice.mochi.effect.mask.mochiScrollFadeMask
import ui.feice.mochi.effect.overscroll.mochiContainedScroll
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import com.amplayer.navidrome.core.model.LocalDirectoryListing
import com.amplayer.navidrome.core.model.LocalDirectorySortOrder
import com.amplayer.navidrome.core.model.LocalFolderNodeSummary
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.navigation.LibraryTitleZoomIconVisual
import com.amplayer.navidrome.ui.navigation.LibraryTitleZoomKey
import com.amplayer.navidrome.ui.navigation.LocalLibraryTitleZoomParentRoute
import com.amplayer.navidrome.ui.navigation.LocalLibraryTitleZoomRegistry
import com.amplayer.navidrome.ui.navigation.libraryTitleZoomAccessory
import com.amplayer.navidrome.ui.navigation.libraryTitleZoomIcon
import com.amplayer.navidrome.ui.navigation.libraryTitleZoomLabel
import com.amplayer.navidrome.ui.navigation.libraryTitleZoomRow

internal fun LazyListScope.localFolderBrowserItems(
    listing: LocalDirectoryListing,
    location: LocalFolderNavLocation,
    sortMode: LocalDirectorySortOrder,
    localFolders: List<LocalFolderStats>,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    canLocatePlaying: Boolean,
    deferColdLoad: Boolean,
    onSelectBreadcrumb: (LocalFolderNavLocation) -> Unit,
    onEnterFolder: (LocalFolderNodeSummary) -> Unit,
    onToggleSortMode: (LocalDirectorySortOrder) -> Unit,
    onLocateCurrentPlaying: () -> Unit,
    onPlayCurrentDirectory: () -> Unit,
    onPlayDirectoryRecursive: () -> Unit,
    onPlaySongAtIndex: (songs: List<Song>, index: Int) -> Unit,
    onOpenSongMenu: (song: Song, anchorY: Float, anchorBounds: Rect) -> Unit,
    onOpenSourceManagement: () -> Unit,
) {
    item(key = "local_browser_header") {
        val colors = AmTheme.colors
        val rootDisplayName = remember(location.rootId, localFolders) {
            val id = location.rootId ?: return@remember null
            localFolders.firstOrNull { it.rootId == id || it.uri == id || it.displayName == id }?.displayName
                ?: id.substringAfterLast('/').ifBlank { id }
        }
        val rootLabel = stringResource(R.string.local_browser_root_breadcrumb)
        val breadcrumbs = remember(rootLabel, rootDisplayName, location) {
            LocalFolderBrowserLogic.buildBreadcrumbs(
                rootLabel = rootLabel,
                rootDisplayName = rootDisplayName,
                location = location,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Breadcrumb bar (Tier C inner horizontal overscroll isolation + edge fade mask)
            val breadcrumbScrollState = rememberScrollState()
            val breadcrumbOverscroll = rememberMochiOverscrollEffect()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .mochiScrollFadeMask(breadcrumbScrollState, extent = 20.dp, vertical = false)
                    .mochiContainedScroll(breadcrumbOverscroll)
                    .horizontalScroll(breadcrumbScrollState, overscrollEffect = breadcrumbOverscroll)
                    .testTag("local_folder_breadcrumbs"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                breadcrumbs.forEachIndexed { idx, segment ->
                    val isLast = idx == breadcrumbs.lastIndex
                    val crumbInteractionSource = remember { MutableInteractionSource() }
                    Text(
                        text = segment.label,
                        style = AmTheme.typography.subhead.copy(
                            fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (isLast) colors.labelPrimary else colors.brandText,
                        modifier = Modifier
                            .testTag("local_breadcrumb_$idx")
                            .clip(AmHardwareShapes.Capsule)
                            .background(
                                if (isLast) colors.surfaceElevated else colors.brandContainer,
                                AmHardwareShapes.Capsule,
                            )
                            .weiloTrackRowPressFeedback(
                                shape = AmHardwareShapes.Capsule,
                                interactionSource = crumbInteractionSource,
                                tint = if (isLast) colors.labelPrimary else colors.brandPrimary,
                            )
                            .clickable(
                                interactionSource = crumbInteractionSource,
                                indication = null,
                            ) {
                                onSelectBreadcrumb(
                                    LocalFolderNavLocation(
                                        rootId = segment.rootId,
                                        relativePath = segment.relativePath,
                                    ),
                                )
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                    if (!isLast) {
                        Image(
                            painter = rememberVectorPainter(WeiloMochiIcons.chevronForward()),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(colors.labelTertiary),
                            modifier = Modifier
                                .padding(horizontal = 2.dp)
                                .size(13.dp),
                        )
                    }
                }
            }

            // Action strip: Locate playing + Sort toggle + Play current / recursive
            WeiloMochiChipGroup(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(0.dp),
                spacing = 8.dp,
            ) {
                BrowserActionPill(
                    label = stringResource(R.string.local_browser_locate_playing),
                    highlighted = false,
                    enabled = canLocatePlaying,
                    testTag = "local_browser_locate_playing",
                    onClick = onLocateCurrentPlaying,
                )
                val nextSort = if (sortMode == LocalDirectorySortOrder.TRACK_NUMBER) {
                    LocalDirectorySortOrder.FILE_NAME
                } else {
                    LocalDirectorySortOrder.TRACK_NUMBER
                }
                BrowserActionPill(
                    label = stringResource(
                        if (sortMode == LocalDirectorySortOrder.TRACK_NUMBER) {
                            R.string.local_browser_sort_track
                        } else {
                            R.string.local_browser_sort_filename
                        },
                    ),
                    highlighted = false,
                    enabled = true,
                    testTag = "local_browser_sort_toggle",
                    onClick = { onToggleSortMode(nextSort) },
                )
                BrowserActionPill(
                    label = stringResource(R.string.local_browser_play_current),
                    highlighted = true,
                    enabled = listing.songs.isNotEmpty(),
                    testTag = "local_browser_play_current",
                    onClick = onPlayCurrentDirectory,
                )
                BrowserActionPill(
                    label = stringResource(R.string.local_browser_play_recursive),
                    highlighted = false,
                    enabled = listing.folders.isNotEmpty() || listing.songs.isNotEmpty(),
                    testTag = "local_browser_play_recursive",
                    onClick = onPlayDirectoryRecursive,
                )
            }
        }
    }

    if (listing.folders.isEmpty() && listing.songs.isEmpty()) {
        item(key = "local_browser_empty") {
            val colors = AmTheme.colors
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 36.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.local_browser_empty),
                    style = AmTheme.typography.subhead,
                    color = colors.labelSecondary,
                )
                if (localFolders.isEmpty()) {
                    BrowserActionPill(
                        label = stringResource(R.string.local_browser_manage_sources),
                        highlighted = true,
                        enabled = true,
                        testTag = "local_browser_empty_manage_sources",
                        onClick = onOpenSourceManagement,
                    )
                }
            }
        }
        return
    }

    itemsIndexed(
        items = listing.folders,
        key = { _, folder -> "folder_${folder.rootId}_${folder.relativePath}" },
        contentType = { _, _ -> "local_folder_node" },
    ) { index, folder ->
        val colors = AmTheme.colors
        val rowInteractionSource = remember { MutableInteractionSource() }
        val titleZoomRegistry = LocalLibraryTitleZoomRegistry.current
        val parentRoute = LocalLibraryTitleZoomParentRoute.current
        val folderZoomKey = LibraryTitleZoomKey.LocalFolder(
            rootId = folder.rootId,
            relativePath = folder.relativePath,
        )
        val folderSourceId = "local_folder_${folder.rootId}_${folder.relativePath}"
        val folderIcon = WeiloMochiIcons.folder(selected = false)
        val baseBodyStyle = AmTheme.typography.body
        val folderNameStyle = remember(baseBodyStyle) {
            baseBodyStyle.copy(fontWeight = FontWeight.Medium)
        }
        val folderIconVisual = remember(folderIcon, colors.brandPrimary, colors.brandContainer) {
            LibraryTitleZoomIconVisual(
                icon = folderIcon,
                tint = colors.brandPrimary,
                containerColor = colors.brandContainer,
                containerCornerDp = 6f,
                slotSizeDp = 40f,
                iconSizeDp = 20f,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .libraryTitleZoomRow(
                    key = folderZoomKey,
                    sourceId = folderSourceId,
                    label = folder.name,
                    textStyle = folderNameStyle,
                    textColor = colors.labelPrimary,
                    iconVisual = folderIconVisual,
                )
                .testTag("local_folder_node_${folder.relativePath}")
                .weiloTrackRowPressFeedback(
                    shape = AmShapes.ArtworkThumb,
                    interactionSource = rowInteractionSource,
                )
                .clickable(
                    interactionSource = rowInteractionSource,
                    indication = null,
                    onClick = {
                        titleZoomRegistry?.selectSourceForNextTransition(
                            key = folderZoomKey,
                            parentRoute = parentRoute,
                            sourceId = folderSourceId,
                        )
                        onEnterFolder(folder)
                    },
                )
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .libraryTitleZoomIcon(key = folderZoomKey, sourceId = folderSourceId)
                    .clip(AmHardwareShapes.ListThumb)
                    .background(colors.brandContainer, AmHardwareShapes.ListThumb),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(folderIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.brandPrimary),
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = folder.name,
                    style = folderNameStyle,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.libraryTitleZoomLabel(
                        key = folderZoomKey,
                        sourceId = folderSourceId,
                    ),
                )
                val subfolderLabel = if (folder.subfolderCount > 0) {
                    androidx.compose.ui.res.stringResource(
                        com.amplayer.navidrome.R.string.local_browser_subfolder_count,
                        folder.subfolderCount,
                    )
                } else {
                    null
                }
                val songLabel = if (folder.songCount > 0 || folder.subfolderCount == 0) {
                    androidx.compose.ui.res.stringResource(
                        com.amplayer.navidrome.R.string.local_browser_song_count,
                        folder.songCount,
                    )
                } else {
                    null
                }
                val summary = listOfNotNull(subfolderLabel, songLabel).joinToString(" · ")
                Text(
                    text = summary,
                    style = AmTheme.typography.caption1.tabularNumbers,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    modifier = Modifier.libraryTitleZoomAccessory(
                        key = folderZoomKey,
                        sourceId = folderSourceId,
                    ),
                )
            }
            Image(
                painter = rememberVectorPainter(AmIcons.ChevronRight),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.labelTertiary),
                modifier = Modifier
                    .size(16.dp)
                    .libraryTitleZoomAccessory(
                        key = folderZoomKey,
                        sourceId = folderSourceId,
                    ),
            )
        }
        if (index < listing.folders.lastIndex || listing.songs.isNotEmpty()) {
            AmHairlineDivider(startIndent = 52.dp)
        }
    }

    itemsIndexed(
        items = listing.songs,
        key = { _, song -> "song_${song.id}" },
        contentType = { _, _ -> "local_folder_song" },
    ) { index, song ->
        LocalTechSongRow(
            song = song,
            isCurrent = song.id == currentPlayingSongId,
            isPlaying = isPlaying,
            deferColdLoad = deferColdLoad,
            onClick = { onPlaySongAtIndex(listing.songs, index) },
            onOpenMenu = { anchorY, anchorBounds -> onOpenSongMenu(song, anchorY, anchorBounds) },
            modifier = Modifier.testTag("local_folder_song_${song.id}"),
        )
        if (index < listing.songs.lastIndex) {
            AmHairlineDivider(startIndent = 56.dp)
        }
    }
}

@Composable
private fun BrowserActionPill(
    label: String,
    highlighted: Boolean,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    WeiloMochiChip(
        label = label,
        selected = highlighted,
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.testTag(testTag),
    )
}
