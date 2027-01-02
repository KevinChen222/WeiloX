package com.amplayer.navidrome.ui.library

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.ui.common.RootTabLargeTitleMetrics
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmHapticController
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconSpec
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.ui.FavoritesCategory
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorBanner
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginPaginatedSlice
import com.amplayer.navidrome.ui.showSongMenu
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.Text

@Composable
internal fun StarredCategorySelectorHeader(
    visibleBuiltInCategories: List<FavoritesCategory>,
    favoriteCustomSections: ImmutableList<PluginLibrarySectionSpec>,
    allTabLabels: List<String>,
    selectedTabIndex: Int,
    summaryText: String,
    onSelectBuiltInCategory: (FavoritesCategory) -> Unit,
    onSelectCustomSection: (PluginLibrarySectionSpec) -> Unit,
) {
    val colors = AmTheme.colors
    val totalTabCount = visibleBuiltInCategories.size + favoriteCustomSections.size
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val selectTabByIndex: (Int) -> Unit = { idx ->
            if (idx < visibleBuiltInCategories.size) {
                visibleBuiltInCategories.getOrNull(idx)?.let(onSelectBuiltInCategory)
            } else {
                favoriteCustomSections.getOrNull(idx - visibleBuiltInCategories.size)
                    ?.let(onSelectCustomSection)
            }
        }
        val tabTestTagForIndex: (Int) -> String = { idx ->
            if (idx < visibleBuiltInCategories.size) {
                "favorites_tab_${visibleBuiltInCategories[idx].testTagSuffix}"
            } else {
                val sec = favoriteCustomSections[idx - visibleBuiltInCategories.size]
                "favorites_tab_custom_${sec.id}"
            }
        }
        val tabKeyForIndex: (Int) -> String = { idx ->
            if (idx < visibleBuiltInCategories.size) visibleBuiltInCategories[idx].testTagSuffix
            else favoriteCustomSections[idx - visibleBuiltInCategories.size].id
        }
        val segmentedAutoMod = allTabLabels.indices.fold(Modifier as Modifier) { acc, idx ->
            val key = tabKeyForIndex(idx)
            acc.automationTarget(
                id = "library.starred.tab",
                type = AutomationTargetType.BUTTON,
                label = allTabLabels[idx],
                dataId = key,
                entryId = key,
                selected = idx == selectedTabIndex,
                onClick = { selectTabByIndex(idx) },
            )
        }
        if (totalTabCount <= 4) {
            WeiloMochiSegmentedControl(
                items = allTabLabels,
                selectedIndex = selectedTabIndex,
                onSelect = selectTabByIndex,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(segmentedAutoMod)
                    .testTag("favorites_category_segmented"),
                optionTestTag = tabTestTagForIndex,
            )
        } else {
            WeiloMochiChipGroup(
                wrap = false,
                contentPadding = PaddingValues(horizontal = 0.dp),
                spacing = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("favorites_category_segmented"),
            ) {
                allTabLabels.forEachIndexed { idx, label ->
                    val key = tabKeyForIndex(idx)
                    WeiloMochiChip(
                        label = label,
                        selected = idx == selectedTabIndex,
                        onClick = { selectTabByIndex(idx) },
                        modifier = Modifier
                            .testTag(tabTestTagForIndex(idx))
                            .automationTarget(
                                id = "library.starred.tab",
                                type = AutomationTargetType.BUTTON,
                                label = label,
                                dataId = key,
                                entryId = key,
                                selected = idx == selectedTabIndex,
                                onClick = { selectTabByIndex(idx) },
                            ),
                    )
                }
            }
        }
        Text(
            text = summaryText,
            style = AmTheme.typography.subhead.tabularNumbers,
            color = colors.labelSecondary,
            modifier = Modifier.testTag("favorites_category_summary"),
        )
    }
}

internal data class StarredGridRenderContext(
    val isNavTransitioning: Boolean,
    val contextMenu: AmContextMenuState?,
    val playlistActions: PlaylistActions,
    val songActions: SongActions,
    val appMenuBackdrop: LiquidBackdrop?,
    val haptics: AmHapticController,
    val playAllLabel: String,
    val shuffleAllLabel: String,
    val unstarLabel: String,
    val starLabel: String,
    val openArtistLabel: String,
    val moreActionsLabel: String,
    val filledStarIcon: ImageVector,
    val artistNameStyle: TextStyle,
    val artistCountStyle: TextStyle,
    val monogramStyle: TextStyle,
)

internal fun LazyGridScope.starredSongsGridItems(
    songs: ImmutableList<Song>,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    pluginSlice: PluginPaginatedSlice<Song>?,
    onRetry: (() -> Unit)?,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)?,
    onPlaySongsAtIndex: (songs: List<Song>, startIndex: Int, shuffle: Boolean) -> Unit,
    ctx: StarredGridRenderContext,
) {
    if (starredSliceEmptyOrErrorOrLoading(
            isEmpty = songs.isEmpty(),
            pluginSlice = pluginSlice,
            loadingKey = "favorites_loading_songs",
            errorKey = "favorites_error_songs",
            emptyKey = "favorites_empty_songs",
            emptyTitleRes = R.string.favorites_empty_songs_title,
            emptyMessageRes = R.string.favorites_empty_songs_message,
            emptyIcon = WeiloMochiIcons.Star,
            onRetry = onRetry,
            onOpenPluginAuth = onOpenPluginAuth,
        )
    ) return

    item(
        key = "favorites_songs_actions",
        span = { GridItemSpan(maxLineSpan) },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FavoritesPrimaryActionButton(
                label = ctx.playAllLabel,
                icon = AmIcons.Play,
                testTag = "favorites_songs_play_all",
                onClick = {
                    ctx.haptics.tick()
                    onPlaySongsAtIndex(songs, 0, false)
                },
                modifier = Modifier.weight(1f),
            )
            FavoritesPrimaryActionButton(
                label = ctx.shuffleAllLabel,
                icon = AmIcons.Shuffle,
                testTag = "favorites_songs_shuffle_all",
                onClick = {
                    ctx.haptics.tick()
                    onPlaySongsAtIndex(songs, 0, true)
                },
                modifier = Modifier.weight(1f),
            )
        }
    }

    gridItemsIndexed(
        items = songs,
        key = { index, song -> "fav_song_${index}_${song.id}" },
        span = { _, _ -> GridItemSpan(maxLineSpan) },
        contentType = { _, _ -> "favorite_song_row" },
    ) { index, song ->
        val colors = AmTheme.colors
        val isCurrent = song.id == currentPlayingSongId
        val openSongMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
            ctx.contextMenu?.showSongMenu(
                song = song,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = anchorBounds,
                isDarkSurface = colors.isDark,
                backdrop = ctx.appMenuBackdrop,
                accentColor = colors.brandPrimary,
                onPlaySingleSongOnly = ctx.songActions::playSingleSongOnly,
                onPlayNext = ctx.songActions::playNext,
                onPlayLater = ctx.songActions::playLater,
                showQueueActions = true,
                onToggleStar = ctx.songActions::toggleStar,
                onAddToPlaylist = { ctx.playlistActions.add(listOf(it)) },
                onGoToAlbum = ctx.songActions::goToAlbum,
                onGoToPodcast = ctx.songActions::goToPodcast,
                onGoToArtists = ctx.songActions::goToArtists,
                onShowMediaInfo = ctx.songActions::showMediaInfo,
                onRateSong = ctx.songActions.rateSongCallbackFor(song),
            )
        }
        Column(modifier = Modifier.fillMaxWidth()) {
            TrackSwipeActionRow(
                itemKey = "fav_song_${index}_${song.id}",
                song = song,
                onPlayNext = { ctx.songActions.playNext(song) },
                onPlayLater = { ctx.songActions.playLater(song) },
                onToggleFavorite = { ctx.songActions.toggleStar(song) },
                onAddToPlaylist = { ctx.playlistActions.add(listOf(song)) },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("favorite_song_row_${song.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val rowInteraction = remember { MutableInteractionSource() }
                    val rowIndication = amTrackRowPressIndication()
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(AmHardwareShapes.ListThumb)
                            .clickable(
                                interactionSource = rowInteraction,
                                indication = rowIndication,
                                onClick = { onPlaySongsAtIndex(songs, index, false) },
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AmCoverArtwork(
                            request = SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240),
                            contentDescription = song.title,
                            shape = AmShapes.ArtworkThumb,
                            deferColdLoad = ctx.isNavTransitioning,
                            modifier = Modifier.size(44.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = song.title,
                                style = AmTheme.typography.body.copy(
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (isCurrent) colors.brandText else colors.labelPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = song.displayArtist,
                                style = AmTheme.typography.caption1,
                                color = colors.labelSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (isCurrent) {
                            AmNowPlayingEqualizerBars(isPlaying = isPlaying)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .testTag("favorite_song_star_${song.id}")
                            .semantics {
                                role = Role.Button
                                contentDescription = ctx.unstarLabel
                            }
                            .clickable {
                                ctx.haptics.tick()
                                ctx.songActions.toggleStar(song)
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
                            openSongMenu(anchorY, anchorBounds)
                        },
                        testTag = "favorite_song_more_${song.id}",
                        contentDescription = ctx.moreActionsLabel,
                        onClickLabel = ctx.moreActionsLabel,
                    )
                }
            }
            if (index < songs.lastIndex) {
                AmHairlineDivider(startIndent = 54.dp)
            }
        }
    }
    starredAppendLoadingItem(
        key = "favorites_songs_append_loading",
        visible = pluginSlice?.isLoading == true,
    )
}

internal fun <T> LazyGridScope.starredSliceEmptyOrErrorOrLoading(
    isEmpty: Boolean,
    pluginSlice: PluginPaginatedSlice<T>?,
    loadingKey: String,
    errorKey: String,
    emptyKey: String,
    emptyTitleRes: Int,
    emptyMessageRes: Int,
    emptyIcon: WeiloMochiIconSpec,
    onRetry: (() -> Unit)?,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)?,
): Boolean {
    if (!isEmpty) return false
    if (pluginSlice != null && pluginSlice.isLoading) {
        item(
            key = loadingKey,
            span = { GridItemSpan(maxLineSpan) },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                WeiloMochiActivityIndicator(size = 24.dp, color = AmTheme.colors.brandPrimary)
            }
        }
        return true
    }
    val errorMsg = pluginSlice?.errorMessage
    if (pluginSlice != null && errorMsg != null) {
        val remediation: PluginErrorRemediation? = pluginSlice.errorRemediation
        item(
            key = errorKey,
            span = { GridItemSpan(maxLineSpan) },
        ) {
            PluginErrorBanner(
                message = errorMsg,
                remediation = remediation,
                onRetry = onRetry,
                onOpenPluginAuth = onOpenPluginAuth,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        return true
    }
    item(
        key = emptyKey,
        span = { GridItemSpan(maxLineSpan) },
    ) {
        MochiEmptyState(
            title = stringResource(emptyTitleRes),
            message = stringResource(emptyMessageRes),
            icon = {
                WeiloMochiIcon(spec = emptyIcon, selected = false, size = 40.dp)
            },
            modifier = Modifier
                .padding(top = 24.dp)
                .testTag(emptyKey),
        )
    }
    return true
}

internal fun LazyGridScope.starredAppendLoadingItem(
    key: String,
    visible: Boolean,
) {
    if (!visible) return
    item(
        key = key,
        span = { GridItemSpan(maxLineSpan) },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            WeiloMochiActivityIndicator(size = 20.dp, color = AmTheme.colors.brandPrimary)
        }
    }
}

internal object LibraryHeaderCollapseMetrics {
    val CollapseStartDp = RootTabLargeTitleMetrics.TopOffset
    val PinThresholdDp = 30.dp
    val CollapseEndDp = 38.dp
}

private fun sanitizePositivePx(value: Float): Float = if (value.isFinite() && value > 0f) value else 0f

internal fun computeLibraryLargeHeaderSafeTranslationYPx(scrollPx: Float, topOffsetPx: Float): Float =
    (sanitizePositivePx(scrollPx) - sanitizePositivePx(topOffsetPx)).coerceAtLeast(0f)

internal fun computeLibraryLargeHeaderTrailingAlpha(scrollPx: Float, collapseStartPx: Float, pinThresholdPx: Float): Float {
    val scroll = sanitizePositivePx(scrollPx)
    val start = sanitizePositivePx(collapseStartPx)
    val pin = maxOf(start, sanitizePositivePx(pinThresholdPx))
    return if (scroll <= start) 1f else if (scroll >= pin) 0f else (1f - (scroll - start) / (pin - start).coerceAtLeast(1f)).coerceIn(0f, 1f)
}

internal fun computeLibraryPinnedActionsAlpha(scrollPx: Float, pinThresholdPx: Float, collapseEndPx: Float): Float {
    val scroll = sanitizePositivePx(scrollPx)
    val pin = sanitizePositivePx(pinThresholdPx)
    val end = maxOf(pin, sanitizePositivePx(collapseEndPx))
    return if (scroll <= pin) 0f else if (scroll >= end) 1f else ((scroll - pin) / (end - pin).coerceAtLeast(1f)).coerceIn(0f, 1f)
}
