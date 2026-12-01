package com.amplayer.navidrome.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleHeader
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmPinnedGlassTopBar
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuTrigger
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.motion.amElasticPullStretch
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.components.liquidGlassSurface
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import kotlin.math.abs
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.delay

private enum class SearchScopeFilter(val label: String) {
    ALL("全部"),
    ARTISTS("艺人"),
    ALBUMS("专辑"),
    SONGS("歌曲"),
}

private val GenreGradientPalettes: List<Pair<Color, Color>> = listOf(
    Color(0xFFFA233B) to Color(0xFFFF6A5B),
    Color(0xFF5856D6) to Color(0xFFAF52DE),
    Color(0xFF007AFF) to Color(0xFF32ADE6),
    Color(0xFFFF9500) to Color(0xFFFF3B30),
    Color(0xFF30B0C7) to Color(0xFF34C759),
    Color(0xFFE63975) to Color(0xFFFF7A9E),
    Color(0xFF2B6CB0) to Color(0xFF4FD1C5),
    Color(0xFF8E24AA) to Color(0xFFD81B60),
)

/**
 * iOS 26 Apple Music Search screen featuring a bottom-docked frosted Liquid Glass search pill
 * anchored thumb-reachably above the floating bottom dock & soft keyboard, paired with saturated
 * dual-tone genre browse cards and grouped online (`search3`) / offline (`FTS4`) results above.
 */
@Composable
fun SearchScreen(
    activeServer: ServerConfig?,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onCommitSearch: (String) -> Unit,
    recentSearches: ImmutableList<String>,
    onClearRecentSearches: () -> Unit,
    searchState: SearchUiResult,
    genres: ImmutableList<Genre>,
    sampleAlbums: ImmutableList<Album>,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    onOpenSettings: (() -> Unit)? = null,
    onOpenGenre: (String) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onPlaySong: (Song) -> Unit,
    onPlayAlbumQuick: (Album, Boolean, Boolean) -> Unit,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
    onToggleStarSong: (Song) -> Unit,
    onGoToAlbum: (ServerId, String) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onShowMediaInfo: (Song) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    autoFocusRequestToken: Int = 0,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val bottomClearance = LocalAmBottomChromePadding.current
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val searchFocusRequester = remember { FocusRequester() }
    var isSearchFieldFocused by remember { mutableStateOf(false) }
    var isSearchBarExpanded by rememberSaveable { mutableStateOf(searchQuery.isBlank()) }
    var lastHandledAutoFocusToken by rememberSaveable { mutableIntStateOf(0) }
    var localExpandRequestToken by remember { mutableIntStateOf(0) }
    val collapseState = rememberLargeTitleCollapseState(listState)
    var scopeFilter by rememberSaveable { mutableStateOf(SearchScopeFilter.ALL) }

    val imeBottomDp = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    val isImeVisible = imeBottomDp > 0.dp
    val canDismissImeOnBlankTap by rememberUpdatedState(
        isSearchFieldFocused || isImeVisible || (isSearchBarExpanded && searchQuery.isNotBlank()),
    )
    val dismissKeyboard by rememberUpdatedState {
        focusManager.clearFocus(force = false)
        keyboardController?.hide()
    }
    val dismissKeyboardAndCollapse by rememberUpdatedState {
        focusManager.clearFocus(force = false)
        keyboardController?.hide()
        if (searchQuery.isNotBlank()) {
            isSearchBarExpanded = false
        }
    }
    val pillBottomPadding = if (imeBottomDp > 48.dp) imeBottomDp + 10.dp else bottomClearance + 10.dp
    val listBottomPadding = if (isSearchBarExpanded) {
        maxOf(imeBottomDp + 72.dp, bottomClearance + 78.dp)
    } else {
        bottomClearance + 24.dp
    }

    val pillExpandProgress = remember { Animatable(if (isSearchBarExpanded) 1f else 0f) }
    LaunchedEffect(isSearchBarExpanded) {
        pillExpandProgress.animateTo(
            targetValue = if (isSearchBarExpanded) 1f else 0f,
            animationSpec = if (isSearchBarExpanded) {
                spring(dampingRatio = 0.86f, stiffness = 380f)
            } else {
                spring(dampingRatio = 0.96f, stiffness = 460f)
            },
        )
    }

    // Automatically collapse the floating search pill back to the bottom-right search button when
    // the user closes the soft keyboard (e.g. via system Back) while a query is active.
    var wasImeVisible by remember { mutableStateOf(false) }
    LaunchedEffect(isImeVisible, searchQuery) {
        if (wasImeVisible && !isImeVisible && searchQuery.isNotBlank() && isSearchBarExpanded) {
            focusManager.clearFocus(force = false)
            isSearchBarExpanded = false
        }
        wasImeVisible = isImeVisible
    }

    LaunchedEffect(autoFocusRequestToken, localExpandRequestToken) {
        val triggeredByTabButton = autoFocusRequestToken > 0 &&
            autoFocusRequestToken != lastHandledAutoFocusToken
        val triggeredLocally = localExpandRequestToken > 0
        if (triggeredByTabButton || triggeredLocally) {
            if (triggeredByTabButton) {
                lastHandledAutoFocusToken = autoFocusRequestToken
            }
            isSearchBarExpanded = true
            // Brief frame settle delay lets the pill mount & root transition start cleanly before IME animates.
            delay(120L)
            try {
                searchFocusRequester.requestFocus()
            } catch (_: IllegalStateException) {
                // Skip safely if the field is detached before focus attachment completes.
            }
            keyboardController?.show()
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .collect { scrolling ->
                if (scrolling) {
                    dismissKeyboardAndCollapse()
                }
            }
    }

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = false,
    )

    val genreCoverLookup = remember(sampleAlbums) {
        buildMap<String, SubsonicCoverRequest> {
            sampleAlbums.forEach { album ->
                val coverId = album.coverArtId ?: return@forEach
                album.genres.forEach { g ->
                    putIfAbsent(
                        g.lowercase(),
                        SubsonicCoverRequest(album.serverId, coverId, CoverArtTier.THUMBNAIL_240),
                    )
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("search_screen")
            .background(colors.bgCanvas)
            .nestedScroll(collapseState.overscrollConnection),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .amElasticPullStretch(collapseState.pullOverscrollPx)
                .background(colors.bgCanvas)
                // Observe taps in Final pass without consuming so tapping blank space above the
                // search pill immediately dismisses IME while clickable results still fire on 1st tap.
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Final,
                        )
                        val downPosition = down.position
                        val touchSlop = viewConfiguration.touchSlop
                        var movedBeyondSlop = false
                        var upConsumedByChild = false
                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Final)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if ((change.position - downPosition).getDistance() > touchSlop) {
                                movedBeyondSlop = true
                            }
                            if (!change.pressed) {
                                upConsumedByChild = change.isConsumed
                                break
                            }
                        }
                        if (!movedBeyondSlop && !upConsumedByChild && canDismissImeOnBlankTap) {
                            dismissKeyboardAndCollapse()
                        }
                    }
                }
                .testTag("search_list"),
            // Reserve clearance for the bottom-docked frosted search pill and active IME/dock
            contentPadding = PaddingValues(bottom = listBottomPadding),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "search_large_header") {
                AmLargeTitleHeader(
                    title = "搜索",
                    collapseState = collapseState,
                    trailingContent = if (activeServer != null && onOpenSettings != null) {
                        {
                            UserAvatarButton(
                                initial = activeServer.username.take(1).uppercase().ifBlank { "A" },
                                onClick = onOpenSettings,
                            )
                        }
                    } else {
                        null
                    },
                )
            }

            if (activeServer == null) {
                item(key = "search_no_server") {
                    Text(
                        text = "请先连接 Navidrome 服务器以启用在线 search3 与离线 FTS4 检索。",
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    )
                }
            } else if (searchQuery.isBlank()) {
                if (recentSearches.isNotEmpty()) {
                    item(key = "recent_searches") {
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "最近搜索",
                                    style = AmTheme.typography.headline,
                                    color = colors.labelPrimary,
                                )
                                Text(
                                    text = "清空",
                                    style = AmTheme.typography.subhead,
                                    color = colors.brandPrimary,
                                    modifier = Modifier
                                        .testTag("clear_recent_searches")
                                        .clickable(onClick = onClearRecentSearches),
                                )
                            }
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                recentSearches.forEach { term ->
                                    Text(
                                        text = term,
                                        style = AmTheme.typography.subhead,
                                        color = colors.labelPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .clip(AmShapes.Pill)
                                            .background(colors.surfaceElevated, AmShapes.Pill)
                                            .clickable {
                                                onSearchQueryChange(term)
                                                onCommitSearch(term)
                                                dismissKeyboard()
                                                isSearchBarExpanded = false
                                            }
                                            .padding(horizontal = 14.dp, vertical = 7.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "browse_categories_header") {
                    Text(
                        text = "浏览类别",
                        style = AmTheme.typography.title2,
                        color = colors.labelPrimary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                    )
                }

                val displayGenres = genres.ifEmpty {
                    listOf("Electronic", "Pop", "Jazz", "Classical", "Rock", "Ambient").map {
                        Genre(name = it, serverId = activeServer.id)
                    }
                }
                val rows = displayGenres.chunked(2)
                itemsIndexed(items = rows, key = { idx, pair -> "genre_row_${idx}_${pair.first().name}" }) { _, pair ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        pair.forEach { genre ->
                            GenreBrowseCard(
                                genre = genre,
                                coverRequest = genreCoverLookup[genre.name.lowercase()]
                                    ?: sampleAlbums.firstOrNull()?.let { a ->
                                        a.coverArtId?.let {
                                            SubsonicCoverRequest(a.serverId, it, CoverArtTier.THUMBNAIL_240)
                                        }
                                    },
                                onClick = {
                                    dismissKeyboard()
                                    onOpenGenre(genre.name)
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (pair.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            } else {
                if (!isSearchBarExpanded) {
                    item(key = "search_collapsed_query_bar") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .testTag("search_active_query_chip")
                                    .clip(AmShapes.Pill)
                                    .background(
                                        if (colors.isDark) colors.surfaceElevated else Color(0xFFF0F0F5),
                                        AmShapes.Pill,
                                    )
                                    .border(
                                        width = 0.6.dp,
                                        color = if (colors.isDark) {
                                            Color.White.copy(alpha = 0.12f)
                                        } else {
                                            Color.Black.copy(alpha = 0.08f)
                                        },
                                        shape = AmShapes.Pill,
                                    )
                                    .clickable {
                                        localExpandRequestToken += 1
                                    }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Image(
                                    painter = rememberVectorPainter(AmIcons.Search),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(colors.labelSecondary),
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = searchQuery,
                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                                    color = colors.labelPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = "清除",
                                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.brandPrimary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier
                                    .testTag("search_collapsed_clear")
                                    .clip(AmShapes.Pill)
                                    .clickable {
                                        onSearchQueryChange("")
                                        isSearchBarExpanded = true
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
                item(key = "search_filters_and_source") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            SearchScopeFilter.entries.forEach { scope ->
                                val selected = scope == scopeFilter
                                Text(
                                    text = scope.label,
                                    style = AmTheme.typography.caption1.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = if (selected) Color.White else colors.labelPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier
                                        .testTag("search_filter_${scope.name.lowercase()}")
                                        .clip(AmShapes.Pill)
                                        .background(
                                            if (selected) colors.brandPrimary else colors.surfaceElevated,
                                            AmShapes.Pill,
                                        )
                                        .clickable { scopeFilter = scope }
                                        .padding(horizontal = 13.dp, vertical = 6.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        val sourceLabel = when (searchState.source) {
                            SearchSource.ONLINE_SUBSONIC -> "在线 search3"
                            SearchSource.OFFLINE_FTS -> "离线 FTS4"
                        }
                        Text(
                            text = if (searchState.isLoading) "检索中…" else sourceLabel,
                            style = AmTheme.typography.badgeMicro,
                            color = colors.brandPrimary,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .testTag("search_source_badge")
                                .clip(AmShapes.Pill)
                                .background(colors.brandContainer, AmShapes.Pill)
                                .padding(horizontal = 11.dp, vertical = 4.dp),
                        )
                    }
                }

                if (searchState.isLoading) {
                    item(key = "search_loading") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.brandPrimary,
                            )
                            Text(
                                text = "正在检索…",
                                style = AmTheme.typography.subhead,
                                color = colors.labelSecondary,
                            )
                        }
                    }
                } else if (searchState.results.isEmpty) {
                    item(key = "search_empty") {
                        Text(
                            text = "未找到匹配「${searchState.query}」的结果",
                            style = AmTheme.typography.subhead,
                            color = colors.labelSecondary,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                        )
                    }
                } else {
                    val showArtists = scopeFilter == SearchScopeFilter.ALL || scopeFilter == SearchScopeFilter.ARTISTS
                    if (showArtists && searchState.results.artists.isNotEmpty()) {
                        item(key = "search_artists_header") {
                            Text(
                                text = "艺人",
                                style = AmTheme.typography.headline,
                                color = colors.labelPrimary,
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                        }
                        itemsIndexed(
                            items = searchState.results.artists,
                            key = { _, a -> "sr_ar_${a.id}" },
                        ) { index, artist ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        dismissKeyboardAndCollapse()
                                        onCommitSearch(searchQuery)
                                        onOpenArtist(artist)
                                    }
                                    .padding(horizontal = 20.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                AmCoverArtwork(
                                    request = artist.coverArtId?.let {
                                        SubsonicCoverRequest(artist.serverId, it, CoverArtTier.THUMBNAIL_240)
                                    },
                                    contentDescription = artist.name,
                                    shape = CircleShape,
                                    modifier = Modifier.size(44.dp),
                                    placeholderContent = {
                                        Text(
                                            text = artist.name.take(1).uppercase(),
                                            style = AmTheme.typography.headline,
                                            color = colors.brandPrimary,
                                        )
                                    },
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = artist.name,
                                        style = AmTheme.typography.body,
                                        color = colors.labelPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "艺人 · ${artist.albumCount} 张专辑",
                                        style = AmTheme.typography.caption1,
                                        color = colors.labelSecondary,
                                    )
                                }
                            }
                            if (index < searchState.results.artists.lastIndex) {
                                AmHairlineDivider(startIndent = 76.dp)
                            }
                        }
                    }

                    val showAlbums = scopeFilter == SearchScopeFilter.ALL || scopeFilter == SearchScopeFilter.ALBUMS
                    if (showAlbums && searchState.results.albums.isNotEmpty()) {
                        item(key = "search_albums_header") {
                            Text(
                                text = "专辑",
                                style = AmTheme.typography.headline,
                                color = colors.labelPrimary,
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                        }
                        itemsIndexed(
                            items = searchState.results.albums,
                            key = { _, al -> "sr_al_${al.id}" },
                        ) { index, album ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .amContextMenuTrigger(
                                        onTap = {
                                            dismissKeyboardAndCollapse()
                                            onCommitSearch(searchQuery)
                                            onOpenAlbum(album)
                                        },
                                        onOpenMenu = { anchorY ->
                                            contextMenu?.showAlbumMenu(
                                                album = album,
                                                anchorYFraction = anchorY,
                                                onPlayNow = { onPlayAlbumQuick(it, false, false) },
                                                onShuffle = { onPlayAlbumQuick(it, true, false) },
                                                onPlayNext = { onPlayAlbumQuick(it, false, true) },
                                                onOpenDetail = onOpenAlbum,
                                                onAddToPlaylist = { target ->
                                                    dismissKeyboard()
                                                    playlistActions.addAlbum(target)
                                                },
                                                onGoToArtists = onGoToArtists,
                                            )
                                        },
                                    )
                                    .padding(horizontal = 20.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                AmCoverArtwork(
                                    request = album.coverArtId?.let {
                                        SubsonicCoverRequest(album.serverId, it, CoverArtTier.THUMBNAIL_240)
                                    },
                                    contentDescription = album.title,
                                    shape = AmShapes.ArtworkThumb,
                                    modifier = Modifier.size(46.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = album.title,
                                        style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                                        color = colors.labelPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "专辑 · ${album.displayArtist}",
                                        style = AmTheme.typography.caption1,
                                        color = colors.labelSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (index < searchState.results.albums.lastIndex) {
                                AmHairlineDivider(startIndent = 78.dp)
                            }
                        }
                    }

                    val showSongs = scopeFilter == SearchScopeFilter.ALL || scopeFilter == SearchScopeFilter.SONGS
                    if (showSongs && searchState.results.songs.isNotEmpty()) {
                        item(key = "search_songs_header") {
                            Text(
                                text = "歌曲",
                                style = AmTheme.typography.headline,
                                color = colors.labelPrimary,
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                        }
                        itemsIndexed(
                            items = searchState.results.songs,
                            key = { _, s -> "sr_sg_${s.id}" },
                        ) { index, song ->
                            val isCurrent = song.id == currentPlayingSongId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .amContextMenuTrigger(
                                        onTap = {
                                            dismissKeyboardAndCollapse()
                                            onCommitSearch(searchQuery)
                                            onPlaySong(song)
                                        },
                                        onOpenMenu = { anchorY ->
                                            contextMenu?.showSongMenu(
                                                song = song,
                                                anchorYFraction = anchorY,
                                                onPlayNext = onPlayNextSong,
                                                onPlayLater = onPlayLaterSong,
                                                showQueueActions = true,
                                                onToggleStar = onToggleStarSong,
                                                onAddToPlaylist = { target ->
                                                    dismissKeyboard()
                                                    playlistActions.add(listOf(target))
                                                },
                                                onGoToAlbum = onGoToAlbum,
                                                onGoToArtists = onGoToArtists,
                                                onShowMediaInfo = onShowMediaInfo,
                                            )
                                        },
                                    )
                                    .padding(horizontal = 20.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                AmCoverArtwork(
                                    request = song.coverArtId?.let {
                                        SubsonicCoverRequest(song.serverId, it, CoverArtTier.THUMBNAIL_240)
                                    },
                                    contentDescription = song.title,
                                    shape = AmShapes.ArtworkThumb,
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
                                        text = "歌曲 · ${song.displayArtist}",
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
                            if (index < searchState.results.songs.lastIndex) {
                                AmHairlineDivider(startIndent = 76.dp)
                            }
                        }
                    }
                }
            }
        }

        AmPinnedGlassTopBar(
            title = "搜索",
            visible = collapseState.isPinned,
        )

        // iOS 26 Bottom-Docked Frosted Liquid Glass Search Pill (collapses into bottom-right 🔍 button)
        val pillProgress = pillExpandProgress.value.coerceIn(0f, 1f)
        if (isSearchBarExpanded || pillProgress > 0.01f) {
            val pillTintColor = if (colors.isDark) {
                colors.glassTintBar
            } else {
                Color(0xECF2F2F7)
            }
            val pillBorderColor = if (colors.isDark) {
                colors.glassBorderHighlight
            } else {
                Color.Black.copy(alpha = 0.12f)
            }
            val pillIconColor = if (colors.isDark) colors.labelSecondary else Color(0xFF5A5A62)
            val pillPlaceholderColor = if (colors.isDark) colors.labelTertiary else Color(0xFF7A7A84)

            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = pillBottomPadding)
                    .graphicsLayer {
                        val p = pillExpandProgress.value.coerceIn(0f, 1f)
                        transformOrigin = TransformOrigin(1f, 1f)
                        scaleX = lerp(0.18f, 1f, p)
                        scaleY = lerp(0.55f, 1f, p)
                        translationX = (1f - p) * 4.dp.toPx()
                        translationY = (1f - p) * 34.dp.toPx()
                        alpha = ((p - 0.08f) / 0.92f).coerceIn(0f, 1f)
                    }
                    .height(48.dp)
                    .shadow(
                        elevation = if (colors.isDark) 10.dp else 8.dp,
                        shape = AmShapes.Pill,
                        ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.36f else 0.14f),
                        spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.36f else 0.14f),
                    )
                    .testTag("bottom_docked_search_pill")
                    .liquidGlassSurface(
                        shape = AmShapes.Pill,
                        blurRadius = 22.dp,
                        tintColor = pillTintColor,
                        borderColor = pillBorderColor,
                        backdrop = null,
                    )
                    .clickable(
                        enabled = isSearchBarExpanded,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        try {
                            searchFocusRequester.requestFocus()
                        } catch (_: IllegalStateException) {
                            // Skip safely if not yet attached.
                        }
                        keyboardController?.show()
                    }
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Image(
                    painter = rememberVectorPainter(AmIcons.Search),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(pillIconColor),
                    modifier = Modifier.size(18.dp),
                )
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = "艺人、歌曲、专辑或流派",
                            style = AmTheme.typography.body,
                            color = pillPlaceholderColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        textStyle = AmTheme.typography.body.copy(color = colors.labelPrimary),
                        cursorBrush = SolidColor(colors.brandPrimary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                onCommitSearch(searchQuery)
                                dismissKeyboardAndCollapse()
                            },
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(searchFocusRequester)
                            .onFocusChanged { isSearchFieldFocused = it.isFocused }
                            .testTag("m1_search_input"),
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    Text(
                        text = "清除",
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.brandPrimary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .testTag("m1_search_clear")
                            .clip(AmShapes.Pill)
                            .clickable {
                                onSearchQueryChange("")
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun GenreBrowseCard(
    genre: Genre,
    coverRequest: SubsonicCoverRequest?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = GenreGradientPalettes[abs(genre.name.hashCode()) % GenreGradientPalettes.size]
    Box(
        modifier = modifier
            .height(104.dp)
            .testTag("genre_card_${genre.name}")
            .clip(AmShapes.ArtworkCard)
            .background(
                Brush.linearGradient(
                    colors = listOf(palette.first, palette.second),
                ),
                AmShapes.ArtworkCard,
            )
            .clickable(onClick = onClick)
            .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 14.dp),
    ) {
        if (coverRequest != null) {
            AmCoverArtwork(
                request = coverRequest,
                contentDescription = null,
                shape = AmShapes.ArtworkThumb,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 12.dp, y = 10.dp)
                    .size(58.dp)
                    .graphicsLayer {
                        rotationZ = 18f
                    },
            )
        }
        Text(
            text = genre.name,
            style = AmTheme.typography.headline.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
            ),
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(0.74f),
        )
    }
}
