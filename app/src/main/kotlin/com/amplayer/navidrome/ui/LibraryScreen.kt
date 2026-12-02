package com.amplayer.navidrome.ui

import android.graphics.Paint as AndroidPaint
import android.graphics.Typeface
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleHeader
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmPillButton
import com.amplayer.navidrome.core.designsystem.components.AmPinnedGlassTopBar
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuTrigger
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.motion.amElasticPullStretch
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumSortComparators
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import com.amplayer.navidrome.ui.common.LocalCustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import com.amplayer.navidrome.ui.common.PlaylistCustomCoverPolicy
import com.amplayer.navidrome.ui.common.rememberCustomImagePicker
import com.amplayer.navidrome.ui.common.rememberWritablePlaylistIds
import com.amplayer.navidrome.ui.local.LocalFolderManagerCard
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopOcclusionPx
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.playlists.storageLabel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch

enum class LibrarySubPage {
    ALL_ALBUMS,
    ALL_ARTISTS,
    ALL_PLAYLISTS,
    ALL_GENRES,
    STARRED,
    MUSIC_FOLDERS,
    GENRE_ALBUMS,
}

/**
 * Hoisted scroll states for every [LibrarySubPage] so navigating into an Album, Artist, Playlist,
 * or Genre and pressing Back resumes at the exact prior scroll offset.
 */
@Stable
class LibrarySubPageScrollStates(
    val albumsGridState: LazyGridState,
    val genreAlbumsGridState: LazyGridState,
    val artistsListState: LazyListState,
    val playlistsListState: LazyListState,
    val genresListState: LazyListState,
    val starredListState: LazyListState,
    val foldersListState: LazyListState,
) {
    internal var lastAlbumSortOrder: LibraryAlbumSortOrder? = null
    internal var localReleaseYearSort: LibraryAlbumSortOrder? by mutableStateOf(null)
    internal var lastGenreName: String? = null
}

@Composable
fun rememberLibrarySubPageScrollStates(): LibrarySubPageScrollStates {
    val albumsGridState = rememberLazyGridState()
    val genreAlbumsGridState = rememberLazyGridState()
    val artistsListState = rememberLazyListState()
    val playlistsListState = rememberLazyListState()
    val genresListState = rememberLazyListState()
    val starredListState = rememberLazyListState()
    val foldersListState = rememberLazyListState()
    return remember(
        albumsGridState,
        genreAlbumsGridState,
        artistsListState,
        playlistsListState,
        genresListState,
        starredListState,
        foldersListState,
    ) {
        LibrarySubPageScrollStates(
            albumsGridState = albumsGridState,
            genreAlbumsGridState = genreAlbumsGridState,
            artistsListState = artistsListState,
            playlistsListState = playlistsListState,
            genresListState = genresListState,
            starredListState = starredListState,
            foldersListState = foldersListState,
        )
    }
}

private const val LIBRARY_ALBUM_CARD_CORNER_DP = 10f

private val AzLetters: List<Char> = ('A'..'Z').toList() + '#'

internal sealed interface LibraryAlbumSortPill {
    val testTagSuffix: String

    data class ServerList(
        val type: AlbumListType,
        val sortOrder: LibraryAlbumSortOrder,
    ) : LibraryAlbumSortPill {
        override val testTagSuffix: String = type.name.lowercase()
    }

    data object ReleaseYear : LibraryAlbumSortPill {
        override val testTagSuffix: String = "release_year"
    }
}

internal val LibraryAlbumSortPills: ImmutableList<LibraryAlbumSortPill> = persistentListOf(
    LibraryAlbumSortPill.ServerList(AlbumListType.NEWEST, LibraryAlbumSortOrder.RECENTLY_ADDED),
    LibraryAlbumSortPill.ReleaseYear,
    LibraryAlbumSortPill.ServerList(
        AlbumListType.ALPHABETICAL_BY_NAME,
        LibraryAlbumSortOrder.ALPHABETICAL_BY_NAME,
    ),
    LibraryAlbumSortPill.ServerList(AlbumListType.FREQUENT, LibraryAlbumSortOrder.FREQUENT),
    LibraryAlbumSortPill.ServerList(AlbumListType.RECENT, LibraryAlbumSortOrder.RECENT),
    LibraryAlbumSortPill.ServerList(AlbumListType.STARRED, LibraryAlbumSortOrder.STARRED),
    LibraryAlbumSortPill.ServerList(AlbumListType.RANDOM, LibraryAlbumSortOrder.RANDOM),
)

internal fun AlbumListType.toLibraryAlbumSortOrder(): LibraryAlbumSortOrder = when (this) {
    AlbumListType.NEWEST -> LibraryAlbumSortOrder.RECENTLY_ADDED
    AlbumListType.ALPHABETICAL_BY_NAME -> LibraryAlbumSortOrder.ALPHABETICAL_BY_NAME
    AlbumListType.FREQUENT -> LibraryAlbumSortOrder.FREQUENT
    AlbumListType.RECENT -> LibraryAlbumSortOrder.RECENT
    AlbumListType.STARRED -> LibraryAlbumSortOrder.STARRED
    AlbumListType.RANDOM -> LibraryAlbumSortOrder.RANDOM
    AlbumListType.BY_GENRE -> LibraryAlbumSortOrder.RECENTLY_ADDED
}

@Composable
fun LibraryRootScreen(
    activeServer: ServerConfig?,
    overview: LibraryOverviewState,
    pagedAlbums: LazyPagingItems<Album>,
    hiddenCategories: ImmutableSet<LibraryCategoryKey>,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    onOpenSettings: (() -> Unit)? = null,
    onToggleCategoryVisible: (LibraryCategoryKey) -> Unit,
    onOpenCategory: (LibraryCategoryKey) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onPlayAlbumQuick: (Album, Boolean, Boolean) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onOpenServers: () -> Unit,
    offlineMode: Boolean = false,
    downloadedCount: Int = 0,
    onOpenDownloads: (() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val bottomClearance = LocalAmBottomChromePadding.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val haptics = rememberAmHaptics()
    val collapseState = rememberLargeTitleCollapseState(listState)
    var editMode by remember { mutableStateOf(false) }

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = true,
    )

    val displayedCategories = if (editMode) {
        LibraryCategoryKey.entries
    } else {
        LibraryCategoryKey.entries.filterNot { it in hiddenCategories }
    }

    val pinnedTopBarBottomPx = remember { mutableFloatStateOf(0f) }
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val isOccludedByAlbumZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    val topBarBackdrop = rememberLiquidBackdrop()
    var isTopBarGlassVisible by remember { mutableStateOf(false) }
    val pinnedTopBarSamplingEnabled = (collapseState.isPinned || isTopBarGlassVisible) &&
        !isNavTransitioning &&
        !isOccludedByAlbumZoom &&
        browseBackdropAllowed()

    CompositionLocalProvider(
        LocalAlbumZoomTopOcclusionPx provides {
            if (collapseState.isPinned) pinnedTopBarBottomPx.floatValue else 0f
        },
    ) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("library_root_screen")
            .background(colors.bgCanvas)
            .nestedScroll(collapseState.overscrollConnection),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(topBarBackdrop, enabled = pinnedTopBarSamplingEnabled)
                .background(colors.bgCanvas)
                .amElasticPullStretch(collapseState.pullOverscrollPx)
                .testTag("library_root_list"),
            contentPadding = PaddingValues(bottom = bottomClearance + 16.dp),
        ) {
            item(key = "library_large_header") {
                AmLargeTitleHeader(
                    title = "资料库",
                    collapseState = collapseState,
                    trailingContent = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = if (editMode) "完成" else "编辑",
                                style = AmTheme.typography.headline,
                                color = colors.brandPrimary,
                                modifier = Modifier
                                    .testTag("library_edit_toggle")
                                    .clip(AmShapes.SearchField)
                                    .clickable {
                                        haptics.tick()
                                        editMode = !editMode
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                            if (activeServer != null && onOpenSettings != null) {
                                UserAvatarButton(
                                    initial = activeServer.username.take(1).uppercase().ifBlank { "A" },
                                    onClick = onOpenSettings,
                                )
                            }
                        }
                    },
                )
            }

            if (activeServer == null) {
                item(key = "library_empty_server") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "尚未连接 Navidrome 曲库",
                            style = AmTheme.typography.title3,
                            color = colors.labelPrimary,
                        )
                        Text(
                            text = "添加你的自建 Navidrome 或 OpenSubsonic 服务器后，即可离线优先浏览全部专辑、艺人、歌单与收藏。",
                            style = AmTheme.typography.subhead,
                            color = colors.labelSecondary,
                        )
                        AmPillButton(
                            text = "连接 Navidrome 服务器",
                            onClick = onOpenServers,
                        )
                    }
                }
            } else {
                if (onOpenDownloads != null) {
                    item(key = "cat_downloads") {
                        LibraryCategoryRow(
                            icon = LibraryCategoryIcons.Download,
                            label = if (offlineMode) "已下载（离线模式）" else "已下载与缓存",
                            countLabel = downloadedCount.takeIf { it > 0 }?.toString().orEmpty(),
                            editMode = false,
                            isVisible = true,
                            testTag = "library_cat_downloads",
                            onClick = {
                                haptics.tick()
                                onOpenDownloads()
                            },
                        )
                        AmHairlineDivider(startIndent = 60.dp)
                    }
                }

                // Classic Apple Music Library category rows (52dp height, uniform 22dp vector icon, chevron, 0.5dp indented hairline)
                itemsIndexed(
                    items = displayedCategories,
                    key = { _, cat -> "cat_${cat.name}" },
                ) { index, category ->
                    val isVisible = category !in hiddenCategories
                    val countLabel = when (category) {
                        LibraryCategoryKey.PLAYLISTS -> overview.playlists.size.toString()
                        LibraryCategoryKey.ARTISTS -> overview.artists.size.toString()
                        LibraryCategoryKey.ALBUMS -> pagedAlbums.itemCount.takeIf { it > 0 }?.toString() ?: ""
                        LibraryCategoryKey.GENRES -> overview.genres.size.toString()
                        LibraryCategoryKey.STARRED -> (
                            overview.starred.albums.size +
                                overview.starred.artists.size +
                                overview.starred.songs.size
                            ).toString()
                        LibraryCategoryKey.MUSIC_FOLDERS -> if (activeServer?.isLocalFolder == true) {
                            LocalFolderManifestCodec.decode(activeServer.primaryUrl).size.toString()
                        } else {
                            overview.musicFolders.size.toString()
                        }
                    }
                    LibraryCategoryRow(
                        icon = category.vectorIcon(),
                        label = category.label,
                        countLabel = countLabel,
                        editMode = editMode,
                        isVisible = isVisible,
                        testTag = "library_cat_${category.name.lowercase()}",
                        onClick = {
                            haptics.tick()
                            if (editMode) {
                                onToggleCategoryVisible(category)
                            } else {
                                onOpenCategory(category)
                            }
                        },
                    )
                    AmHairlineDivider(
                        startIndent = if (index == displayedCategories.lastIndex) 20.dp else 60.dp,
                    )
                }

                // Recently Added 2-column G2 Squircle Album Grid
                item(key = "library_recently_added_title") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .padding(top = 22.dp, bottom = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Text(
                            text = "最近添加",
                            style = AmTheme.typography.title2,
                            color = colors.labelPrimary,
                        )
                        if (pagedAlbums.itemCount > 0) {
                            Text(
                                text = "查看全部",
                                style = AmTheme.typography.subhead,
                                color = colors.brandPrimary,
                                modifier = Modifier.clickable {
                                    onOpenCategory(LibraryCategoryKey.ALBUMS)
                                },
                            )
                        }
                    }
                }

                val albumCount = pagedAlbums.itemCount
                val rowCount = (albumCount + 1) / 2
                items(
                    count = rowCount,
                    key = { rowIndex -> "lib_al_row_$rowIndex" },
                ) { rowIndex ->
                    val left = pagedAlbums.safeGet(rowIndex * 2)
                    val right = pagedAlbums.safeGet(rowIndex * 2 + 1)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (left != null) {
                            LibraryGridAlbumCard(
                                album = left,
                                sourceKey = "library_root_recent_${left.id}",
                                onOpenAlbum = onOpenAlbum,
                                onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                                onLongPress = { anchorY, openDetail ->
                                    contextMenu?.showAlbumMenu(
                                        album = left,
                                        anchorYFraction = anchorY,
                                        onAddToPlaylist = playlistActions::addAlbum,
                                        onPlayNow = { onPlayAlbumQuick(it, false, false) },
                                        onShuffle = { onPlayAlbumQuick(it, true, false) },
                                        onPlayNext = { onPlayAlbumQuick(it, false, true) },
                                        onOpenDetail = openDetail,
                                        onGoToArtists = onGoToArtists,
                                    )
                                },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                        if (right != null) {
                            LibraryGridAlbumCard(
                                album = right,
                                sourceKey = "library_root_recent_${right.id}",
                                onOpenAlbum = onOpenAlbum,
                                onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                                onLongPress = { anchorY, openDetail ->
                                    contextMenu?.showAlbumMenu(
                                        album = right,
                                        anchorYFraction = anchorY,
                                        onAddToPlaylist = playlistActions::addAlbum,
                                        onPlayNow = { onPlayAlbumQuick(it, false, false) },
                                        onShuffle = { onPlayAlbumQuick(it, true, false) },
                                        onPlayNext = { onPlayAlbumQuick(it, false, true) },
                                        onOpenDetail = openDetail,
                                        onGoToArtists = onGoToArtists,
                                    )
                                },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        AmPinnedGlassTopBar(
            title = "资料库",
            visible = collapseState.isPinned,
            backdrop = topBarBackdrop,
            canSampleBackdrop = { pinnedTopBarSamplingEnabled },
            onGlassVisibleChanged = { isTopBarGlassVisible = it },
            modifier = Modifier.onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    pinnedTopBarBottomPx.floatValue = coords.boundsInRoot().bottom
                }
            },
        )
    }
    }
}

@Composable
fun LibrarySubPageScreen(
    subPage: LibrarySubPage,
    selectedGenreName: String?,
    activeServer: ServerConfig?,
    overview: LibraryOverviewState,
    selectedAlbumListType: AlbumListType,
    pagedAlbums: LazyPagingItems<Album>,
    pagedGenreAlbums: LazyPagingItems<Album>? = null,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onSelectAlbumListType: (AlbumListType) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onOpenArtist: (Artist) -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onOpenGenre: (String) -> Unit,
    onSelectMusicFolder: (String?) -> Unit,
    onPlayAlbumQuick: (Album, Boolean, Boolean) -> Unit,
    onPlayPlaylistQuick: (Playlist, Boolean) -> Unit,
    onPlaySong: (Song) -> Unit,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
    onToggleStarSong: (Song) -> Unit,
    onGoToAlbum: (ServerId, String) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onShowMediaInfo: (Song) -> Unit,
    localFolders: ImmutableList<LocalFolderStats> = persistentListOf(),
    isLocalScanning: Boolean = false,
    onAddLocalFolder: (folderUri: String) -> Unit = {},
    onToggleLocalFolderEnabled: (folderUri: String, enabled: Boolean) -> Unit = { _, _ -> },
    onRemoveLocalFolder: (folderUri: String) -> Unit = {},
    onRescanActiveLocalFolder: () -> Unit = {},
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    scrollStates: LibrarySubPageScrollStates = rememberLibrarySubPageScrollStates(),
    selectedAlbumSortOrder: LibraryAlbumSortOrder? = null,
    onSelectAlbumSortOrder: ((LibraryAlbumSortOrder) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (handleSystemBack) {
        BackHandler(onBack = onBack)
    }

    val colors = AmTheme.colors
    val bottomClearance = LocalAmBottomChromePadding.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val customArtworkState = LocalCustomArtworkState.current
    val customArtworkController = LocalCustomArtworkController.current
    val createPlaylistServerId = activeServer?.id?.takeIf { subPage == LibrarySubPage.ALL_PLAYLISTS }
    val writablePlaylistIds = rememberWritablePlaylistIds(createPlaylistServerId)
    var pendingCoverServerId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCoverPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    val launchPlaylistCoverPicker = rememberCustomImagePicker { uri ->
        val srvId = pendingCoverServerId?.takeIf { it.isNotBlank() }?.let(::ServerId)
        val plId = pendingCoverPlaylistId?.takeIf { it.isNotBlank() }
        pendingCoverServerId = null
        pendingCoverPlaylistId = null
        if (srvId != null && plId != null) {
            customArtworkController?.importPlaylistCover(srvId, plId, uri)
        }
    }
    val customPlaylistCoverLabel = stringResource(R.string.custom_playlist_cover_action)
    val resetPlaylistCoverLabel = stringResource(R.string.reset_playlist_cover_action)
    val scope = rememberCoroutineScope()
    var activeIndexLetter by remember { mutableStateOf<Char?>(null) }

    val activeGridState = when (subPage) {
        LibrarySubPage.ALL_ALBUMS -> scrollStates.albumsGridState
        LibrarySubPage.GENRE_ALBUMS -> scrollStates.genreAlbumsGridState
        else -> null
    }
    val activeListState = when (subPage) {
        LibrarySubPage.ALL_ARTISTS -> scrollStates.artistsListState
        LibrarySubPage.ALL_PLAYLISTS -> scrollStates.playlistsListState
        LibrarySubPage.ALL_GENRES -> scrollStates.genresListState
        LibrarySubPage.STARRED -> scrollStates.starredListState
        LibrarySubPage.MUSIC_FOLDERS -> scrollStates.foldersListState
        LibrarySubPage.ALL_ALBUMS, LibrarySubPage.GENRE_ALBUMS -> null
    }

    if (activeGridState != null) {
        BindDockScrollMinimization(
            gridState = activeGridState,
            onScrollMinimizedChanged = onScrollMinimizedChanged,
            allowUpwardExpand = true,
        )
    } else if (activeListState != null) {
        BindDockScrollMinimization(
            listState = activeListState,
            onScrollMinimizedChanged = onScrollMinimizedChanged,
            allowUpwardExpand = true,
        )
    }

    val usesExternalAlbumSort = selectedAlbumSortOrder != null && onSelectAlbumSortOrder != null
    val effectiveAlbumSortOrder = when {
        usesExternalAlbumSort -> selectedAlbumSortOrder!!
        scrollStates.localReleaseYearSort != null -> scrollStates.localReleaseYearSort!!
        else -> selectedAlbumListType.toLibraryAlbumSortOrder()
    }
    val useLocalReleaseYearFallback = !usesExternalAlbumSort && effectiveAlbumSortOrder.isReleaseYearSort

    LaunchedEffect(subPage, effectiveAlbumSortOrder) {
        if (subPage == LibrarySubPage.ALL_ALBUMS) {
            val previous = scrollStates.lastAlbumSortOrder
            scrollStates.lastAlbumSortOrder = effectiveAlbumSortOrder
            if (previous != null && previous != effectiveAlbumSortOrder &&
                (scrollStates.albumsGridState.firstVisibleItemIndex > 0 ||
                    scrollStates.albumsGridState.firstVisibleItemScrollOffset > 0)
            ) {
                scrollStates.albumsGridState.scrollToItem(0)
            }
        }
    }

    LaunchedEffect(subPage, selectedGenreName) {
        if (subPage == LibrarySubPage.GENRE_ALBUMS) {
            val previous = scrollStates.lastGenreName
            scrollStates.lastGenreName = selectedGenreName
            if (previous != null && previous != selectedGenreName &&
                (scrollStates.genreAlbumsGridState.firstVisibleItemIndex > 0 ||
                    scrollStates.genreAlbumsGridState.firstVisibleItemScrollOffset > 0)
            ) {
                scrollStates.genreAlbumsGridState.scrollToItem(0)
            }
        }
    }

    val pageTitle = when (subPage) {
        LibrarySubPage.ALL_ALBUMS -> "专辑"
        LibrarySubPage.ALL_ARTISTS -> "艺人"
        LibrarySubPage.ALL_PLAYLISTS -> "播放列表"
        LibrarySubPage.ALL_GENRES -> "流派"
        LibrarySubPage.STARRED -> "红心挚爱"
        LibrarySubPage.MUSIC_FOLDERS -> "音乐文件夹"
        LibrarySubPage.GENRE_ALBUMS -> selectedGenreName ?: "流派专辑"
    }

    val sortedArtists = remember(subPage, overview.sortedArtists, overview.artists, overview.artistLetterIndexMap) {
        if (subPage != LibrarySubPage.ALL_ARTISTS) {
            emptyList()
        } else if (overview.artistLetterIndexMap.isNotEmpty() || overview.artists.isEmpty()) {
            // Fast path: pre-sorted off the UI thread in LibraryBrowseViewModel.
            overview.sortedArtists
        } else {
            overview.artists.sortedBy { it.name.lowercase() }
        }
    }

    val artistLetterIndexMap = remember(subPage, overview.artistLetterIndexMap, sortedArtists) {
        if (subPage != LibrarySubPage.ALL_ARTISTS) {
            emptyMap()
        } else if (overview.artistLetterIndexMap.isNotEmpty() || sortedArtists.isEmpty()) {
            overview.artistLetterIndexMap
        } else {
            buildLetterIndexMap(sortedArtists.map { it.name }, headerOffset = 0)
        }
    }

    val albumSnapshot = if (subPage == LibrarySubPage.ALL_ALBUMS) pagedAlbums.itemSnapshotList else null
    val fallbackReleaseYearAlbums = remember(
        subPage,
        useLocalReleaseYearFallback,
        albumSnapshot,
        effectiveAlbumSortOrder,
    ) {
        if (subPage == LibrarySubPage.ALL_ALBUMS && useLocalReleaseYearFallback && albumSnapshot != null) {
            AlbumSortComparators.sortByReleaseYear(
                albums = albumSnapshot.items,
                descending = effectiveAlbumSortOrder == LibraryAlbumSortOrder.RELEASE_YEAR_DESC,
            )
        } else {
            emptyList()
        }
    }
    val albumCount = when {
        subPage != LibrarySubPage.ALL_ALBUMS -> 0
        useLocalReleaseYearFallback -> fallbackReleaseYearAlbums.size
        else -> pagedAlbums.itemCount
    }
    val albumLetterIndexMap = remember(
        subPage,
        albumSnapshot,
        fallbackReleaseYearAlbums,
        useLocalReleaseYearFallback,
        effectiveAlbumSortOrder,
    ) {
        if (subPage != LibrarySubPage.ALL_ALBUMS) {
            emptyMap()
        } else if (useLocalReleaseYearFallback) {
            if (fallbackReleaseYearAlbums.isEmpty()) {
                emptyMap()
            } else {
                val map = mutableMapOf<Char, Int>()
                fallbackReleaseYearAlbums.forEachIndexed { idx, album ->
                    val letter = indexLetterFor(album.title)
                    if (letter !in map) {
                        map[letter] = 1 + idx
                    }
                }
                map
            }
        } else if (albumSnapshot == null || albumSnapshot.isEmpty()) {
            emptyMap()
        } else {
            // Index 0 is the full-span sort header item; album items start at index 1.
            val map = mutableMapOf<Char, Int>()
            albumSnapshot.forEachIndexed { idx, album ->
                val title = album?.title ?: return@forEachIndexed
                val letter = indexLetterFor(title)
                if (letter !in map) {
                    map[letter] = 1 + idx
                }
            }
            map
        }
    }

    val showAzBar = subPage == LibrarySubPage.ALL_ARTISTS || subPage == LibrarySubPage.ALL_ALBUMS
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val contentPadding = PaddingValues(
        start = 20.dp,
        end = if (showAzBar) 34.dp else 20.dp,
        top = statusBarTop + AmTheme.spacing.pinnedTopBarHeight + 12.dp,
        bottom = bottomClearance + 16.dp,
    )

    val collapseState = if (activeGridState != null) {
        rememberLargeTitleCollapseState(activeGridState)
    } else {
        rememberLargeTitleCollapseState(activeListState!!)
    }

    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val isOccludedByAlbumZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    val topBarBackdrop = rememberLiquidBackdrop()
    var isTopBarGlassVisible by remember { mutableStateOf(true) }
    val isTopBarVisible = true
    val pinnedTopBarSamplingEnabled = (isTopBarVisible || isTopBarGlassVisible) &&
        !isNavTransitioning &&
        !isOccludedByAlbumZoom &&
        browseBackdropAllowed()
    val pinnedTopBarBottomPx = remember { mutableFloatStateOf(0f) }

    CompositionLocalProvider(
        LocalAlbumZoomTopOcclusionPx provides { pinnedTopBarBottomPx.floatValue },
    ) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("library_subpage_${subPage.name.lowercase()}")
            .background(colors.bgCanvas)
            .nestedScroll(collapseState.overscrollConnection),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(topBarBackdrop, enabled = pinnedTopBarSamplingEnabled)
                .background(colors.bgCanvas),
        ) {
        if (activeGridState != null) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                state = activeGridState,
                modifier = Modifier
                    .fillMaxSize()
                    .amElasticPullStretch(collapseState.pullOverscrollPx),
                contentPadding = contentPadding,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (subPage) {
                    LibrarySubPage.ALL_ALBUMS -> {
                        item(
                            key = "album_sort_bar",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                LibraryAlbumSortPills.forEach { pill ->
                                    val selected = when (pill) {
                                        is LibraryAlbumSortPill.ServerList ->
                                            effectiveAlbumSortOrder == pill.sortOrder
                                        LibraryAlbumSortPill.ReleaseYear ->
                                            effectiveAlbumSortOrder.isReleaseYearSort
                                    }
                                    val label = when (pill) {
                                        is LibraryAlbumSortPill.ServerList ->
                                            pill.sortOrder.pillLabel(selected)
                                        LibraryAlbumSortPill.ReleaseYear ->
                                            if (selected) {
                                                effectiveAlbumSortOrder.pillLabel(selected = true)
                                            } else {
                                                LibraryAlbumSortOrder.RELEASE_YEAR_DESC.pillLabel(selected = false)
                                            }
                                    }
                                    Text(
                                        text = label,
                                        style = AmTheme.typography.caption1.copy(
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        ),
                                        color = if (selected) Color.White else colors.labelPrimary,
                                        modifier = Modifier
                                            .testTag("album_sort_${pill.testTagSuffix}")
                                            .clip(AmShapes.Pill)
                                            .background(
                                                if (selected) colors.brandPrimary else colors.surfaceElevated,
                                                AmShapes.Pill,
                                            )
                                            .clickable {
                                                when (pill) {
                                                    LibraryAlbumSortPill.ReleaseYear -> {
                                                        val nextOrder = effectiveAlbumSortOrder.toggledReleaseYearOrder()
                                                        if (usesExternalAlbumSort) {
                                                            onSelectAlbumSortOrder?.invoke(nextOrder)
                                                        } else {
                                                            scrollStates.localReleaseYearSort = nextOrder
                                                        }
                                                    }
                                                    is LibraryAlbumSortPill.ServerList -> {
                                                        if (usesExternalAlbumSort) {
                                                            onSelectAlbumSortOrder?.invoke(pill.sortOrder)
                                                        } else {
                                                            scrollStates.localReleaseYearSort = null
                                                            onSelectAlbumListType(pill.type)
                                                        }
                                                    }
                                                }
                                            }
                                            .padding(horizontal = 15.dp, vertical = 7.dp),
                                    )
                                }
                            }
                        }

                        if (albumCount == 0) {
                            val isRefreshing = pagedAlbums.loadState.refresh is LoadState.Loading
                            item(
                                key = "all_albums_empty_${effectiveAlbumSortOrder.name}",
                                span = { GridItemSpan(maxLineSpan) },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 28.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (isRefreshing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                            color = colors.brandPrimary,
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(
                                            text = "正在加载专辑…",
                                            style = AmTheme.typography.subhead,
                                            color = colors.labelSecondary,
                                        )
                                    } else {
                                        Text(
                                            text = "暂无此类专辑",
                                            style = AmTheme.typography.subhead,
                                            color = colors.labelSecondary,
                                        )
                                    }
                                }
                            }
                        } else {
                            items(
                                count = albumCount,
                                key = { index ->
                                    if (useLocalReleaseYearFallback) {
                                        "all_al_${effectiveAlbumSortOrder.name}_${fallbackReleaseYearAlbums[index].id}"
                                    } else {
                                        "all_al_${effectiveAlbumSortOrder.name}_$index"
                                    }
                                },
                            ) { index ->
                                val album = if (useLocalReleaseYearFallback) {
                                    if (index == fallbackReleaseYearAlbums.lastIndex &&
                                        pagedAlbums.itemCount > 0
                                    ) {
                                        pagedAlbums.safeGet(pagedAlbums.itemCount - 1)
                                    }
                                    fallbackReleaseYearAlbums.getOrNull(index)
                                } else {
                                    pagedAlbums.safeGet(index)
                                }
                                if (album != null) {
                                    LibraryGridAlbumCard(
                                        album = album,
                                        sourceKey = "library_all_albums_${effectiveAlbumSortOrder.name}_${album.id}",
                                        onOpenAlbum = onOpenAlbum,
                                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                                        deferColdLoad = isNavTransitioning,
                                        onLongPress = { anchorY, openDetail ->
                                            contextMenu?.showAlbumMenu(
                                                album = album,
                                                anchorYFraction = anchorY,
                                                onAddToPlaylist = playlistActions::addAlbum,
                                                onPlayNow = { onPlayAlbumQuick(it, false, false) },
                                                onShuffle = { onPlayAlbumQuick(it, true, false) },
                                                onPlayNext = { onPlayAlbumQuick(it, false, true) },
                                                onOpenDetail = openDetail,
                                                onGoToArtists = onGoToArtists,
                                            )
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                } else {
                                    Spacer(modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }

                    LibrarySubPage.GENRE_ALBUMS -> {
                        val genreItems = pagedGenreAlbums
                        val count = genreItems?.itemCount ?: 0
                        if (count == 0) {
                            val isRefreshing = genreItems?.loadState?.refresh is LoadState.Loading
                            item(
                                key = "genre_empty_${selectedGenreName.orEmpty()}",
                                span = { GridItemSpan(maxLineSpan) },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 24.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (isRefreshing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                            color = colors.brandPrimary,
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(
                                            text = "正在加载「$pageTitle」专辑…",
                                            style = AmTheme.typography.subhead,
                                            color = colors.labelSecondary,
                                        )
                                    } else {
                                        Text(
                                            text = "暂无「$pageTitle」专辑",
                                            style = AmTheme.typography.subhead,
                                            color = colors.labelSecondary,
                                        )
                                    }
                                }
                            }
                        } else {
                            items(
                                count = count,
                                key = { index -> "genre_al_${selectedGenreName.orEmpty()}_$index" },
                            ) { index ->
                                val album = genreItems?.safeGet(index)
                                if (album != null) {
                                    LibraryGridAlbumCard(
                                        album = album,
                                        sourceKey = "library_genre_${selectedGenreName.orEmpty()}_album_${album.id}",
                                        onOpenAlbum = onOpenAlbum,
                                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                                        deferColdLoad = isNavTransitioning,
                                        onLongPress = { anchorY, openDetail ->
                                            contextMenu?.showAlbumMenu(
                                                album = album,
                                                anchorYFraction = anchorY,
                                                onAddToPlaylist = playlistActions::addAlbum,
                                                onPlayNow = { onPlayAlbumQuick(it, false, false) },
                                                onShuffle = { onPlayAlbumQuick(it, true, false) },
                                                onPlayNext = { onPlayAlbumQuick(it, false, true) },
                                                onOpenDetail = openDetail,
                                                onGoToArtists = onGoToArtists,
                                            )
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                } else {
                                    Spacer(modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }

                    else -> Unit
                }
            }
        } else if (activeListState != null) {
            val artistNameStyle = AmTheme.typography.body.copy(color = colors.labelPrimary)
            val artistCountStyle = AmTheme.typography.caption1.tabularNumbers.copy(color = colors.labelSecondary)
            val monogramStyle = AmTheme.typography.headline.copy(color = colors.brandPrimary)
            LazyColumn(
                state = activeListState,
                modifier = Modifier
                    .fillMaxSize()
                    .amElasticPullStretch(collapseState.pullOverscrollPx),
                contentPadding = contentPadding,
            ) {
                when (subPage) {
                    LibrarySubPage.ALL_ARTISTS -> {
                    itemsIndexed(
                        items = sortedArtists,
                        key = { _, a -> a.id },
                        contentType = { _, _ -> "artist_row" },
                    ) { index, artist ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("artist_row_${artist.id}")
                                .clickable { onOpenArtist(artist) }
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
                                BasicText(
                                    text = "${artist.albumCount} 张专辑",
                                    style = artistCountStyle,
                                    maxLines = 1,
                                )
                            }
                        }
                        if (index < sortedArtists.lastIndex) {
                            AmHairlineDivider(startIndent = 58.dp)
                        }
                    }
                }

                LibrarySubPage.ALL_PLAYLISTS -> {
                    itemsIndexed(items = overview.playlists, key = { _, p -> p.id }) { index, playlist ->
                        val canCustomizeCover = customArtworkController != null &&
                            PlaylistCustomCoverPolicy.canCustomizeCover(playlist, writablePlaylistIds, activeServer)
                        val hasCustomCover = customArtworkState.hasPlaylistCover(playlist.serverId, playlist.id)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("playlist_row_${playlist.id}")
                                .amContextMenuTrigger(
                                    onTap = { onOpenPlaylist(playlist) },
                                    onOpenMenu = { anchorY ->
                                        contextMenu?.showPlaylistMenu(
                                            playlist = playlist,
                                            anchorYFraction = anchorY,
                                            onPlayNow = { onPlayPlaylistQuick(it, false) },
                                            onShuffle = { onPlayPlaylistQuick(it, true) },
                                            onOpenDetail = onOpenPlaylist,
                                            canCustomizeCover = canCustomizeCover,
                                            hasCustomCover = hasCustomCover,
                                            customCoverLabel = customPlaylistCoverLabel,
                                            resetCoverLabel = resetPlaylistCoverLabel,
                                            onCustomizeCover = { target ->
                                                pendingCoverServerId = target.serverId.value
                                                pendingCoverPlaylistId = target.id
                                                launchPlaylistCoverPicker()
                                            },
                                            onResetCover = { target ->
                                                customArtworkController?.resetPlaylistCover(target.serverId, target.id)
                                            },
                                        )
                                    },
                                )
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            PlaylistCoverArtwork(
                                playlist = playlist,
                                tier = CoverArtTier.THUMBNAIL_240,
                                contentDescription = playlist.name,
                                shape = AmShapes.ArtworkThumb,
                                deferColdLoad = isNavTransitioning,
                                modifier = Modifier.size(48.dp),
                                placeholderContent = {
                                    Image(
                                        painter = rememberVectorPainter(AmIcons.MusicNote),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(colors.labelTertiary),
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = playlist.name,
                                    style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                                    color = colors.labelPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${playlist.storageLabel} · ${playlist.songCount} 首曲目",
                                    style = AmTheme.typography.caption1.tabularNumbers,
                                    color = colors.labelSecondary,
                                )
                            }
                            Image(
                                painter = rememberVectorPainter(AmIcons.ChevronRight),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.labelTertiary),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        if (index < overview.playlists.lastIndex) {
                            AmHairlineDivider(startIndent = 60.dp)
                        }
                    }
                }

                LibrarySubPage.ALL_GENRES -> {
                    itemsIndexed(items = overview.genres, key = { _, g -> g.name }) { index, genre ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .clickable { onOpenGenre(genre.name) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = genre.name,
                                style = AmTheme.typography.body,
                                color = colors.labelPrimary,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "${genre.albumCount} 专辑 · ${genre.songCount} 曲",
                                    style = AmTheme.typography.caption1.tabularNumbers,
                                    color = colors.labelSecondary,
                                )
                                Image(
                                    painter = rememberVectorPainter(AmIcons.ChevronRight),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        if (index < overview.genres.lastIndex) {
                            AmHairlineDivider()
                        }
                    }
                }

                LibrarySubPage.STARRED -> {
                    itemsIndexed(items = overview.starred.songs, key = { _, s -> s.id }) { index, song ->
                        val isCurrent = song.id == currentPlayingSongId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .amContextMenuTrigger(
                                    onTap = { onPlaySong(song) },
                                    onOpenMenu = { anchorY ->
                                        contextMenu?.showSongMenu(
                                            song = song,
                                            anchorYFraction = anchorY,
                                            onPlayNext = onPlayNextSong,
                                            onPlayLater = onPlayLaterSong,
                                            showQueueActions = true,
                                            onToggleStar = onToggleStarSong,
                                            onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                            onGoToAlbum = onGoToAlbum,
                                            onGoToArtists = onGoToArtists,
                                            onShowMediaInfo = onShowMediaInfo,
                                        )
                                    },
                                )
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            AmCoverArtwork(
                                request = SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240),
                                contentDescription = song.title,
                                shape = AmShapes.ArtworkThumb,
                                deferColdLoad = isNavTransitioning,
                                modifier = Modifier.size(44.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = song.title,
                                    style = AmTheme.typography.body.copy(
                                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    color = if (isCurrent) colors.brandPrimary else colors.labelPrimary,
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
                            } else {
                                Image(
                                    painter = rememberVectorPainter(LibraryCategoryIcons.HeartOutline),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(colors.brandPrimary.copy(alpha = 0.85f)),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        if (index < overview.starred.songs.lastIndex) {
                            AmHairlineDivider(startIndent = 54.dp)
                        }
                    }
                }

                LibrarySubPage.MUSIC_FOLDERS -> {
                    if (activeServer?.isLocalFolder == true) {
                        item(key = "local_folder_manager") {
                            val mergedFolders = remember(activeServer.primaryUrl, localFolders) {
                                LocalFolderManifestCodec.mergeWithStats(
                                    rawPrimaryUrl = activeServer.primaryUrl,
                                    scannedStats = localFolders,
                                ).toImmutableList()
                            }
                            LocalFolderManagerCard(
                                folders = mergedFolders,
                                isScanning = isLocalScanning,
                                onAddFolder = onAddLocalFolder,
                                onToggleFolderEnabled = onToggleLocalFolderEnabled,
                                onRemoveFolder = onRemoveLocalFolder,
                                onRescan = onRescanActiveLocalFolder,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    } else {
                        item(key = "folder_all") {
                            val allSelected = activeServer?.musicFolderId == null
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .clickable { onSelectMusicFolder(null) },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "全部音乐文件夹",
                                    style = AmTheme.typography.body.copy(
                                        fontWeight = if (allSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    color = if (allSelected) colors.brandPrimary else colors.labelPrimary,
                                )
                                if (allSelected) {
                                    Text(text = "✓", color = colors.brandPrimary, fontWeight = FontWeight.Bold)
                                }
                            }
                            AmHairlineDivider()
                        }
                        items(items = overview.musicFolders, key = { it.id }) { folder ->
                            val selected = activeServer?.musicFolderId == folder.id
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .clickable { onSelectMusicFolder(folder.id) },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = folder.name,
                                    style = AmTheme.typography.body.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    color = if (selected) colors.brandPrimary else colors.labelPrimary,
                                )
                                if (selected) {
                                    Text(text = "✓", color = colors.brandPrimary, fontWeight = FontWeight.Bold)
                                }
                            }
                            AmHairlineDivider()
                        }
                    }
                }

                else -> Unit
            }
        }
        }
        }

        // Right-edge draggable A-Z + # quick alphabet index bar with O-Haptics ticks
        if (showAzBar) {
            val letterMap = if (subPage == LibrarySubPage.ALL_ARTISTS) artistLetterIndexMap else albumLetterIndexMap
            AlphabetFastIndexBar(
                activeLetter = activeIndexLetter,
                onSelectLetter = { letter ->
                    activeIndexLetter = letter
                    val targetIdx = resolveClosestIndex(letterMap, letter)
                    if (targetIdx != null) {
                        scope.launch {
                            when {
                                activeGridState != null -> activeGridState.scrollToItem(targetIdx)
                                activeListState != null -> activeListState.scrollToItem(targetIdx)
                            }
                        }
                    }
                },
                onRelease = { activeIndexLetter = null },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .statusBarsPadding()
                    .padding(top = AmTheme.spacing.pinnedTopBarHeight, bottom = bottomClearance, end = 2.dp),
            )
        }

        // Floating crimson letter preview bubble while scrubbing A-Z bar
        activeIndexLetter?.let { letter ->
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(64.dp)
                    .clip(AmShapes.ArtworkCard)
                    .background(colors.brandPrimary.copy(alpha = 0.92f), AmShapes.ArtworkCard),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = letter.toString(),
                    style = AmTheme.typography.largeTitle,
                    color = Color.White,
                )
            }
        }

        AmPinnedGlassTopBar(
            title = pageTitle,
            visible = isTopBarVisible,
            backdrop = topBarBackdrop,
            canSampleBackdrop = { pinnedTopBarSamplingEnabled },
            onGlassVisibleChanged = { isTopBarGlassVisible = it },
            modifier = Modifier.onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    pinnedTopBarBottomPx.floatValue = coords.boundsInRoot().bottom
                }
            },
            onBackClick = onBack,
            backLabel = "资料库",
            actions = {
                if (createPlaylistServerId != null) {
                    IconButton(
                        onClick = { playlistActions.create(createPlaylistServerId) },
                        modifier = Modifier.size(44.dp).testTag("library_create_playlist"),
                    ) {
                        Image(
                            painter = rememberVectorPainter(AmIcons.Plus),
                            contentDescription = "新建播放列表",
                            colorFilter = ColorFilter.tint(colors.brandPrimary),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            },
        )
    }
    }
}

@Composable
private fun AlphabetFastIndexBar(
    activeLetter: Char?,
    onSelectLetter: (Char) -> Unit,
    onRelease: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val haptics = rememberAmHaptics()
    val density = LocalDensity.current
    val currentOnSelectLetter by rememberUpdatedState(onSelectLetter)
    val currentOnRelease by rememberUpdatedState(onRelease)
    val letterStrings = remember { AzLetters.map { it.toString() } }
    var barHeightPx by remember { mutableStateOf(1) }
    var lastEmittedLetter by remember { mutableStateOf<Char?>(null) }

    fun emitForY(y: Float) {
        val fraction = (y / barHeightPx.coerceAtLeast(1)).coerceIn(0f, 0.999f)
        val idx = (fraction * AzLetters.size).toInt().coerceIn(0, AzLetters.lastIndex)
        val letter = AzLetters[idx]
        if (letter != lastEmittedLetter) {
            lastEmittedLetter = letter
            haptics.tick()
            currentOnSelectLetter(letter)
        }
    }

    val textSizePx = with(density) { 10.sp.toPx() }
    val activeColorArgb = colors.brandPrimary.toArgb()
    val normalColorArgb = colors.brandPrimary.copy(alpha = 0.80f).toArgb()
    val normalPaint = remember(textSizePx, normalColorArgb) {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            textAlign = AndroidPaint.Align.CENTER
            textSize = textSizePx
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = normalColorArgb
        }
    }
    val activePaint = remember(textSizePx, activeColorArgb) {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            textAlign = AndroidPaint.Align.CENTER
            textSize = textSizePx * 1.08f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = activeColorArgb
        }
    }

    // Single Canvas leaf replaces 27 Material3 Text composables so entering Artists / Albums avoids
    // 27 cold TextLayout + CompositionLocal passes during the 120Hz push animation.
    Canvas(
        modifier = modifier
            .width(24.dp)
            .fillMaxHeight(0.76f)
            .testTag("az_index_bar")
            .onSizeChanged { barHeightPx = it.height.coerceAtLeast(1) }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = { offset ->
                        emitForY(offset.y)
                        tryAwaitRelease()
                        lastEmittedLetter = null
                        currentOnRelease()
                    },
                )
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { offset -> emitForY(offset.y) },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        emitForY(change.position.y)
                    },
                    onDragEnd = {
                        lastEmittedLetter = null
                        currentOnRelease()
                    },
                    onDragCancel = {
                        lastEmittedLetter = null
                        currentOnRelease()
                    },
                )
            },
    ) {
        val count = AzLetters.size
        if (count == 0 || size.height <= 1f) return@Canvas
        val slotHeight = size.height / count.toFloat()
        val centerX = size.width * 0.5f
        val baselineOffset = (normalPaint.descent() + normalPaint.ascent()) * 0.5f
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            for (i in 0 until count) {
                val letter = AzLetters[i]
                val paint = if (letter == activeLetter) activePaint else normalPaint
                val centerY = slotHeight * (i + 0.5f)
                native.drawText(letterStrings[i], centerX, centerY - baselineOffset, paint)
            }
        }
    }
}

@Composable
private fun LibraryGridAlbumCard(
    album: Album,
    sourceKey: String,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)?,
    onLongPress: (Float, (Album) -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    deferColdLoad: Boolean = false,
) {
    val colors = AmTheme.colors
    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
    val openAlbumTile: (Album) -> Unit = { target ->
        val anchor = boundsRef.toAnchor(
            sourceKey = sourceKey,
            cornerRadiusDp = LIBRARY_ALBUM_CARD_CORNER_DP,
        )
        if (onOpenAlbumWithAnchor != null && anchor != null) {
            onOpenAlbumWithAnchor(target, anchor)
        } else {
            onOpenAlbum(target)
        }
    }
    Column(
        modifier = modifier
            .testTag("library_album_card_${album.id}")
            .amContextMenuTrigger(
                onTap = { openAlbumTile(album) },
                onOpenMenu = { anchorY -> onLongPress(anchorY, openAlbumTile) },
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AmCoverArtwork(
            request = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
            contentDescription = album.title,
            shape = AmShapes.ArtworkCard,
            deferColdLoad = deferColdLoad,
            modifier = Modifier
                .fillMaxWidth()
                .albumZoomSourceArtwork(
                    sourceKey = sourceKey,
                    boundsRef = boundsRef,
                ),
            placeholderContent = {
                Image(
                    painter = rememberVectorPainter(AmIcons.MusicNote),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(28.dp),
                )
            },
        )
        Text(
            text = album.title,
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = buildString {
                append(album.displayArtist)
                album.year?.takeIf { it > 0 }?.let { append(" · $it") }
            },
            style = AmTheme.typography.caption1,
            color = colors.labelSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun indexLetterFor(raw: String): Char {
    val ch = raw.trim().firstOrNull()?.uppercaseChar() ?: return '#'
    return if (ch in 'A'..'Z') ch else '#'
}

private fun buildLetterIndexMap(names: List<String>, headerOffset: Int): Map<Char, Int> {
    val result = mutableMapOf<Char, Int>()
    names.forEachIndexed { index, name ->
        val letter = indexLetterFor(name)
        if (letter !in result) {
            result[letter] = headerOffset + index
        }
    }
    return result
}

private fun resolveClosestIndex(map: Map<Char, Int>, letter: Char): Int? {
    map[letter]?.let { return it }
    val pos = AzLetters.indexOf(letter).coerceAtLeast(0)
    for (i in pos until AzLetters.size) {
        map[AzLetters[i]]?.let { return it }
    }
    for (i in pos downTo 0) {
        map[AzLetters[i]]?.let { return it }
    }
    return null
}

private fun <T : Any> LazyPagingItems<T>.safePeek(index: Int): T? =
    if (index in 0 until itemCount) peek(index) else null

private fun <T : Any> LazyPagingItems<T>.safeGet(index: Int): T? =
    if (index in 0 until itemCount) this[index] else null

@Composable
private fun LibraryCategoryRow(
    icon: ImageVector,
    label: String,
    countLabel: String,
    editMode: Boolean,
    isVisible: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = AmTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(AmTheme.spacing.libraryCategoryRowHeight)
            .testTag(testTag)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (editMode) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(
                        if (isVisible) colors.brandPrimary else Color.Transparent,
                        CircleShape,
                    )
                    .border(
                        width = 1.5.dp,
                        color = if (isVisible) colors.brandPrimary else colors.labelTertiary,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (isVisible) {
                    Text(
                        text = "✓",
                        fontSize = 12.sp,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
        }

        Box(
            modifier = Modifier.size(28.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.brandPrimary),
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            style = AmTheme.typography.title3.copy(
                fontSize = 19.sp,
                fontWeight = FontWeight.Normal,
            ),
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!editMode && countLabel.isNotEmpty() && countLabel != "0") {
            Text(
                text = countLabel,
                style = AmTheme.typography.subhead.tabularNumbers,
                color = colors.labelSecondary,
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        if (!editMode) {
            Image(
                painter = rememberVectorPainter(AmIcons.ChevronRight),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.labelTertiary),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

private fun LibraryCategoryKey.vectorIcon(): ImageVector = when (this) {
    LibraryCategoryKey.PLAYLISTS -> AmIcons.QueueList
    LibraryCategoryKey.ARTISTS -> LibraryCategoryIcons.Artist
    LibraryCategoryKey.ALBUMS -> AmIcons.Library
    LibraryCategoryKey.GENRES -> LibraryCategoryIcons.Genre
    LibraryCategoryKey.STARRED -> LibraryCategoryIcons.HeartOutline
    LibraryCategoryKey.MUSIC_FOLDERS -> LibraryCategoryIcons.Folder
}

/**
 * Cohesive SF-Symbols-aligned monochrome outline icons (24x24 viewport, uniform 2.0f stroke,
 * round caps/joins) for Library category rows, replacing mismatched Unicode/emoji text glyphs.
 */
private object LibraryCategoryIcons {
    private val StrokeBrush = SolidColor(Color.White)

    val Download: ImageVector by lazy {
        ImageVector.Builder(
            name = "LibraryDownload",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = StrokeBrush,
                strokeLineWidth = 2.0f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 4f)
                lineTo(12f, 15.2f)
                moveTo(8f, 11.4f)
                lineTo(12f, 15.5f)
                lineTo(16f, 11.4f)
                moveTo(4.5f, 16.5f)
                verticalLineTo(18.2f)
                curveTo(4.5f, 19.3f, 5.4f, 20.2f, 6.5f, 20.2f)
                horizontalLineTo(17.5f)
                curveTo(18.6f, 20.2f, 19.5f, 19.3f, 19.5f, 18.2f)
                verticalLineTo(16.5f)
            }
        }.build()
    }

    val Artist: ImageVector by lazy {
        ImageVector.Builder(
            name = "LibraryArtist",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = StrokeBrush,
                strokeLineWidth = 2.0f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Head circle
                moveTo(15.5f, 7.8f)
                arcTo(3.5f, 3.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 8.5f, 7.8f)
                arcTo(3.5f, 3.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 15.5f, 7.8f)
                close()
                // Shoulders arc
                moveTo(5.2f, 19.6f)
                curveTo(5.8f, 16.1f, 8.5f, 14.2f, 12f, 14.2f)
                curveTo(15.5f, 14.2f, 18.2f, 16.1f, 18.8f, 19.6f)
            }
        }.build()
    }

    val Genre: ImageVector by lazy {
        ImageVector.Builder(
            name = "LibraryGenre",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = StrokeBrush,
                strokeLineWidth = 2.0f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(10.5f, 4.5f)
                horizontalLineTo(5.8f)
                curveTo(5.1f, 4.5f, 4.5f, 5.1f, 4.5f, 5.8f)
                verticalLineTo(10.5f)
                curveTo(4.5f, 11.0f, 4.7f, 11.5f, 5.1f, 11.9f)
                lineTo(12.3f, 19.1f)
                curveTo(13.1f, 19.9f, 14.3f, 19.9f, 15.1f, 19.1f)
                lineTo(19.1f, 15.1f)
                curveTo(19.9f, 14.3f, 19.9f, 13.1f, 19.1f, 12.3f)
                lineTo(11.9f, 5.1f)
                curveTo(11.5f, 4.7f, 11.0f, 4.5f, 10.5f, 4.5f)
                close()
                // Small tag hole
                moveTo(8.9f, 8.3f)
                arcTo(0.8f, 0.8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 7.3f, 8.3f)
                arcTo(0.8f, 0.8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 8.9f, 8.3f)
                close()
            }
        }.build()
    }

    val HeartOutline: ImageVector by lazy {
        ImageVector.Builder(
            name = "LibraryHeartOutline",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = StrokeBrush,
                strokeLineWidth = 2.0f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 19.6f)
                curveTo(12f, 19.6f, 4.2f, 14.7f, 4.2f, 9.2f)
                curveTo(4.2f, 6.6f, 6.2f, 4.7f, 8.6f, 4.7f)
                curveTo(10.1f, 4.7f, 11.3f, 5.5f, 12f, 6.7f)
                curveTo(12.7f, 5.5f, 13.9f, 4.7f, 15.4f, 4.7f)
                curveTo(17.8f, 4.7f, 19.8f, 6.6f, 19.8f, 9.2f)
                curveTo(19.8f, 14.7f, 12f, 19.6f, 12f, 19.6f)
                close()
            }
        }.build()
    }

    val Folder: ImageVector by lazy {
        ImageVector.Builder(
            name = "LibraryFolder",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = StrokeBrush,
                strokeLineWidth = 2.0f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3.8f, 7.2f)
                curveTo(3.8f, 6.1f, 4.7f, 5.2f, 5.8f, 5.2f)
                horizontalLineTo(9.3f)
                lineTo(11.2f, 7.2f)
                horizontalLineTo(18.2f)
                curveTo(19.3f, 7.2f, 20.2f, 8.1f, 20.2f, 9.2f)
                verticalLineTo(17.0f)
                curveTo(20.2f, 18.1f, 19.3f, 19.0f, 18.2f, 19.0f)
                horizontalLineTo(5.8f)
                curveTo(4.7f, 19.0f, 3.8f, 18.1f, 3.8f, 17.0f)
                verticalLineTo(7.2f)
                close()
            }
        }.build()
    }
}
