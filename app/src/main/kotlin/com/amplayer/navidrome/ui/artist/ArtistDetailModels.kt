package com.amplayer.navidrome.ui.artist

import android.graphics.Bitmap
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumSortComparators
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ArtistDiscographySection
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ArtistReleaseCategory
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginArtistActionCapabilities
import com.amplayer.navidrome.core.source.PluginArtistHeroImage
import com.amplayer.navidrome.core.source.PluginArtistSectionKind
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginNormalizedPoint
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.data.ArtistPageStyle
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.DetailCornerGlassSpec
import com.amplayer.navidrome.ui.browse.PluginArtistSectionsLoadState
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

@Immutable data class ArtistLayoutMetrics(
    val horizontalPadding: Dp,
    val cardSpacing: Dp,
    val nextPeekWidth: Dp,
    val largeColumnWidth: Dp,
    val regularCardWidth: Dp,
    val heroHeight: Dp,
) {
    val songRowHeight: Dp = 56.dp
    val songCoverSize: Dp = 48.dp
    val songTextGap: Dp = 12.dp
    val sectionHeaderToContentGap: Dp = 15.dp
    val sectionInterGroupGap: Dp = 38.dp
    val cardCornerRadius: Dp = 10.dp
    val songCoverCornerRadius: Dp = 6.dp
    val playButtonSize: Dp = 44.dp
}

internal fun resolveArtistLayoutMetrics(screenWidthDp: Dp): ArtistLayoutMetrics {
    val width = screenWidthDp.value.coerceAtLeast(0f)
    val horizontalPadding = (width * 20f / 420f).roundToInt().dp.coerceIn(16.dp, 24.dp)
    val cardSpacing = (width * 12f / 420f).roundToInt().dp.coerceIn(10.dp, 14.dp)
    val nextPeekWidth = (width * 36f / 420f).roundToInt().dp.coerceIn(28.dp, 44.dp)
    val largeColumnWidth = (screenWidthDp - horizontalPadding - cardSpacing - nextPeekWidth).coerceAtLeast(240.dp)
    val regularCardWidth = ((largeColumnWidth - cardSpacing) / 2f).coerceAtLeast(116.dp)
    return ArtistLayoutMetrics(
        horizontalPadding = horizontalPadding,
        cardSpacing = cardSpacing,
        nextPeekWidth = nextPeekWidth,
        largeColumnWidth = largeColumnWidth,
        regularCardWidth = regularCardWidth,
        heroHeight = screenWidthDp,
    )
}

@Immutable enum class ArtistUiSectionKind {
    ALBUMS,
    SINGLES_AND_EPS,
    LIVE,
    COMPILATIONS,
    REMIXES,
    MIXTAPES,
    APPEARS_ON,
    OTHER,
}

@Immutable data class ArtistUiDiscographySection(
    val kind: ArtistUiSectionKind,
    val albums: ImmutableList<Album>,
    val showPrimaryArtistSubtitle: Boolean,
)

internal fun buildArtistUiDiscographySections(
    sections: List<ArtistDiscographySection>,
    sortOrder: ArtistAlbumSortOrder,
): ImmutableList<ArtistUiDiscographySection> {
    val albumsByKind = LinkedHashMap<ArtistUiSectionKind, MutableList<Album>>()
    for (section in sections) {
        val kind = when (section.category) {
            ArtistReleaseCategory.ALBUM -> ArtistUiSectionKind.ALBUMS
            ArtistReleaseCategory.EP, ArtistReleaseCategory.SINGLE -> ArtistUiSectionKind.SINGLES_AND_EPS
            ArtistReleaseCategory.LIVE -> ArtistUiSectionKind.LIVE
            ArtistReleaseCategory.COMPILATION -> ArtistUiSectionKind.COMPILATIONS
            ArtistReleaseCategory.REMIX -> ArtistUiSectionKind.REMIXES
            ArtistReleaseCategory.MIXTAPE -> ArtistUiSectionKind.MIXTAPES
            ArtistReleaseCategory.APPEARS_ON -> ArtistUiSectionKind.APPEARS_ON
            ArtistReleaseCategory.OTHER -> ArtistUiSectionKind.OTHER
        }
        albumsByKind.getOrPut(kind) { ArrayList() } += section.albums
    }
    return buildList {
        for (kind in ArtistUiSectionKind.entries) {
            val deduped = albumsByKind[kind].orEmpty().distinctBy { it.id }
            if (deduped.isEmpty()) continue
            val ordered = if (kind == ArtistUiSectionKind.SINGLES_AND_EPS) {
                AlbumSortComparators.sortArtistAlbums(deduped, sortOrder)
            } else {
                deduped
            }
            add(
                ArtistUiDiscographySection(
                    kind = kind,
                    albums = ordered.toImmutableList(),
                    showPrimaryArtistSubtitle = kind == ArtistUiSectionKind.APPEARS_ON,
                ),
            )
        }
    }.toImmutableList()
}

internal fun chunkTopSongsIntoColumns(
    songs: List<Song>,
    rowsPerColumn: Int = 4,
): ImmutableList<ImmutableList<IndexedValue<Song>>> {
    if (songs.isEmpty()) return persistentListOf()
    val columnSize = rowsPerColumn.coerceAtLeast(1)
    return songs.withIndex()
        .chunked(columnSize)
        .map { it.toImmutableList() }
        .toImmutableList()
}

internal fun formatArtistSongSubtitle(song: Song): String? {
    val album = song.albumTitle?.trim()?.takeIf { it.isNotEmpty() }
    val year = song.year?.takeIf { it > 0 }?.toString()
    val parts = listOfNotNull(album, year)
    return if (parts.isEmpty()) null else parts.joinToString(" · ")
}

internal fun selectBestArtistHeroImage(
    candidates: List<PluginArtistHeroImage>,
    targetAspectRatio: Float = 1f,
): PluginArtistHeroImage? {
    val valid = candidates.filter { it.url.isNotBlank() }
    if (valid.isEmpty()) return null
    val safeTarget = targetAspectRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
    val withRatio = valid.filter { it.effectiveAspectRatio != null }
    if (withRatio.isEmpty()) return valid.first()
    return withRatio.minWith(
        compareBy<PluginArtistHeroImage> { abs((it.effectiveAspectRatio ?: safeTarget) - safeTarget) }
            .thenByDescending { (it.width ?: 0).toLong() * (it.height ?: 0).toLong() },
    )
}

internal fun resolveHeroImageAlignment(focalPoint: PluginNormalizedPoint?): Alignment {
    if (focalPoint == null || !focalPoint.x.isFinite() || !focalPoint.y.isFinite()) return Alignment.Center
    val horizontalBias = (focalPoint.x * 2f - 1f).coerceIn(-1f, 1f)
    val verticalBias = (focalPoint.y * 2f - 1f).coerceIn(-1f, 1f)
    return BiasAlignment(horizontalBias = horizontalBias, verticalBias = verticalBias)
}

@Immutable sealed interface ArtistFullListDestination {
    val routeKey: String

    @Immutable data object Songs : ArtistFullListDestination {
        override val routeKey: String = "section_all:songs"
    }

    @Immutable data class Discography(val kind: ArtistUiSectionKind) : ArtistFullListDestination {
        override val routeKey: String = "section_all:disc:${kind.name}"
    }

    @Immutable data class PluginSection(val sectionId: String, val title: String) : ArtistFullListDestination {
        override val routeKey: String = "section_all:plugin:$sectionId"
    }

    @Immutable data object SimilarArtists : ArtistFullListDestination {
        override val routeKey: String = "section_all:similar"
    }
}

@Stable internal class ArtistRootChromeBridge(
    defaultSpec: DetailCornerGlassSpec,
    defaultBaseColor: Color,
) {
    var rootLeftSpecProvider: () -> DetailCornerGlassSpec by mutableStateOf({ defaultSpec })
        private set
    var rootRightSpecProvider: () -> DetailCornerGlassSpec by mutableStateOf({ defaultSpec })
        private set
    var rootScrimAlphaProvider: () -> Float by mutableStateOf({ 0f })
        private set
    var rootScrimOverlayAlphaProvider: () -> Float by mutableStateOf({ 0f })
        private set
    var rootScrimBaseColorProvider: () -> Color by mutableStateOf({ defaultBaseColor })
        private set
    var sectionAllScrimAlphaProvider: () -> Float by mutableStateOf({ 0f })
        private set
    private var activeSectionAllToken: Any? = null

    fun updateRoot(
        leftSpecProvider: () -> DetailCornerGlassSpec,
        rightSpecProvider: () -> DetailCornerGlassSpec,
        scrimAlphaProvider: () -> Float,
        scrimOverlayAlphaProvider: () -> Float,
        scrimBaseColorProvider: () -> Color,
    ) {
        rootLeftSpecProvider = leftSpecProvider
        rootRightSpecProvider = rightSpecProvider
        rootScrimAlphaProvider = scrimAlphaProvider
        rootScrimOverlayAlphaProvider = scrimOverlayAlphaProvider
        rootScrimBaseColorProvider = scrimBaseColorProvider
    }

    fun updateSectionAllScrim(token: Any, alphaProvider: () -> Float) {
        activeSectionAllToken = token
        sectionAllScrimAlphaProvider = alphaProvider
    }

    fun clearSectionAllScrim(token: Any) {
        if (activeSectionAllToken === token) {
            activeSectionAllToken = null
            sectionAllScrimAlphaProvider = { 0f }
        }
    }
}

@Immutable data class ArtistResolvedPluginSection(
    val id: String,
    val kind: PluginArtistSectionKind,
    val title: String,
    val subtitle: String? = null,
    val itemType: PluginItemType,
    val items: ImmutableList<PluginShelfItem> = persistentListOf(),
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val loadMoreError: String? = null,
)

@Immutable data class ArtistResolvedPageData(
    val topSongs: ImmutableList<Song> = persistentListOf(),
    val isRankedTopSongs: Boolean = true,
    val topSongsPluginSection: ArtistResolvedPluginSection? = null,
    val discographySections: ImmutableList<ArtistUiDiscographySection> = persistentListOf(),
    val pluginSections: ImmutableList<ArtistResolvedPluginSection> = persistentListOf(),
    val similarArtists: ImmutableList<Artist> = persistentListOf(),
    val similarArtistsPluginSection: ArtistResolvedPluginSection? = null,
    val latestRelease: Album? = null,
    val featuredRelease: Album? = null,
    val heroImages: ImmutableList<PluginArtistHeroImage> = persistentListOf(),
    val pluginSectionsError: String? = null,
)

@Immutable data class ArtistDetailContentState(
    val artistSummary: Artist? = null,
    val artistDetail: ArtistWithAlbums? = null,
    val isLoading: Boolean = false,
    val appearsOnAlbums: ImmutableList<Album> = persistentListOf(),
    val similarArtists: ImmutableList<Artist> = persistentListOf(),
    val biography: String? = null,
    val origin: String? = null,
    val birthDate: String? = null,
    val aliases: ImmutableList<String> = persistentListOf(),
    val region: String? = null,
    val genres: ImmutableList<String> = persistentListOf(),
    val externalUrl: String? = null,
    val heroImages: ImmutableList<PluginArtistHeroImage> = persistentListOf(),
    val latestRelease: Album? = null,
    val featuredRelease: Album? = null,
    val actionCapabilities: PluginArtistActionCapabilities? = null,
    val artistPageStyle: ArtistPageStyle = ArtistPageStyle.Default,
    val pluginArtistSectionsState: PluginArtistSectionsLoadState = PluginArtistSectionsLoadState.Undeclared,
    val errorMessage: String? = null,
    val errorRemediation: PluginErrorRemediation? = null,
)

@Immutable data class ArtistDetailSongsState(
    val pluginSongs: ImmutableList<Song> = persistentListOf(),
    val topSongs: ImmutableList<Song> = persistentListOf(),
    val hasMoreSongs: Boolean = false,
    val isLoadingMoreSongs: Boolean = false,
    val loadMoreSongsError: String? = null,
    val currentPlayingSongId: String? = null,
    val isPlaying: Boolean = false,
)

@Immutable data class ArtistDetailAlbumsPaginationState(
    val hasMoreAlbums: Boolean = false,
    val isLoadingMoreAlbums: Boolean = false,
    val loadMoreAlbumsError: String? = null,
    val initialSortOrder: ArtistAlbumSortOrder = ArtistAlbumSortOrder.Default,
    val selectedSortOrderOverride: ArtistAlbumSortOrder? = null,
)

@Immutable data class ArtistDetailActions(
    val onBack: () -> Unit,
    val onOpenAlbum: (Album) -> Unit,
    val onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    val onShuffleArtist: (Artist, List<Album>, List<Song>) -> Unit,
    val onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    val onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    val onToggleFavoriteArtist: ((Artist) -> Unit)? = null,
    val onShareArtist: (() -> Unit)? = null,
    val onOpenSimilarArtist: ((Artist) -> Unit)? = null,
    val onPlayArtistSongs: ((List<Song>, Int) -> Unit)? = null,
    val onSelectedSortOrderChange: ((ArtistAlbumSortOrder) -> Unit)? = null,
    val onLoadMoreAlbums: (() -> Unit)? = null,
    val onLoadMoreSongs: (() -> Unit)? = null,
    val onLoadMorePluginSection: (String) -> Unit = {},
    val onRetryPluginSection: (String) -> Unit = {},
    val onRetryPluginSections: () -> Unit = {},
    val onPlaylistClick: (Playlist) -> Unit = {},
    val onRetry: (() -> Unit)? = null,
    val onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
    val onScrollMinimizedChanged: ((Boolean) -> Unit)? = null,
)

@Immutable data class ArtistHeroUiState(
    val artist: Artist? = null,
    val customArtistImagePath: String? = null,
    val heroImages: ImmutableList<PluginArtistHeroImage> = persistentListOf(),
    val fallbackAlbum: Album? = null,
    val canPlay: Boolean = false,
)

@Immutable data class ArtistHeroActions(
    val onPrimaryPlay: () -> Unit,
    val onHeroBitmapLoaded: (Bitmap?) -> Unit,
)

@Immutable internal data class ArtistTopChromeUiState(
    val artist: Artist? = null,
    val isFavorite: Boolean = false,
    val canToggleFavorite: Boolean = false,
    val canShare: Boolean = false,
    val hasCustomPhoto: Boolean = false,
    val selectedSortOrder: ArtistAlbumSortOrder = ArtistAlbumSortOrder.Default,
    val hasPlayableContent: Boolean = false,
    val isIos27Style: Boolean = false,
    val isSectionAllOpen: Boolean = false,
    val sectionAllTitle: String = "",
    val chromeBridge: ArtistRootChromeBridge,
    val staticFallbackSpec: DetailCornerGlassSpec,
    val sectionAllCanvasSpec: DetailCornerGlassSpec,
    val slideCoverProvider: () -> Float,
    val isNavTransitioningProvider: () -> Boolean = { false },
    val isSectionTransitioningProvider: () -> Boolean = { false },
    val topChromeKey: AlbumZoomTopChromeKey,
    val backdrop: LiquidBackdrop? = null,
    val scrimCanSampleBackdrop: () -> Boolean = { true },
    val buttonsCanSampleBackdrop: () -> Boolean = { true },
)

@Immutable data class ArtistTopChromeActions(
    val onBack: () -> Unit,
    val onToggleFavorite: (() -> Unit)? = null,
    val onShareArtist: (() -> Unit)? = null,
    val onPlay: () -> Unit,
    val onShuffle: () -> Unit,
    val onPickCustomPhoto: () -> Unit,
    val onResetCustomPhoto: () -> Unit,
    val onSelectSortOrder: (ArtistAlbumSortOrder) -> Unit,
)

@Immutable data class ArtistTopSongsUiState(
    val songs: ImmutableList<Song> = persistentListOf(),
    val isRankedTopSongs: Boolean = true,
    val currentPlayingSongId: String? = null,
    val isPlaying: Boolean = false,
    val hasMoreSongs: Boolean = false,
    val isLoadingMoreSongs: Boolean = false,
    val loadMoreSongsError: String? = null,
    val isDarkSurface: Boolean = false,
    val primaryInk: Color = Color.Unspecified,
    val secondaryInk: Color = Color.Unspecified,
    val dividerColor: Color = Color.Unspecified,
    val artworkBorder: Color = Color.Unspecified,
)

@Immutable data class ArtistSongRowActions(
    val onPlaySongAtIndex: (Int) -> Unit,
    val onOpenAllSongs: () -> Unit,
    val onGoToAlbum: ((Album) -> Unit)? = null,
    val onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    val onLoadMoreSongs: (() -> Unit)? = null,
)

@Immutable data class ArtistAlbumCardStyle(
    val cardCornerRadius: Dp = 10.dp,
    val sourceKeyPrefix: String = "rail",
    val isDarkSurface: Boolean = false,
    val primaryInk: Color = Color.Unspecified,
    val secondaryInk: Color = Color.Unspecified,
    val artworkBorder: Color = Color.Unspecified,
)

@Immutable data class ArtistDiscographyRailUiState(
    val artistKey: String? = null,
    val selectedSortOrder: ArtistAlbumSortOrder = ArtistAlbumSortOrder.Default,
    val hasMoreAlbums: Boolean = false,
    val isLoadingMoreAlbums: Boolean = false,
    val loadMoreAlbumsError: String? = null,
    val showPaginationControls: Boolean = false,
    val isDarkSurface: Boolean = false,
    val primaryInk: Color = Color.Unspecified,
    val secondaryInk: Color = Color.Unspecified,
    val artworkBorder: Color = Color.Unspecified,
)

@Immutable data class ArtistAlbumGridUiState(
    val artistKey: String? = null,
    val selectedSortOrder: ArtistAlbumSortOrder = ArtistAlbumSortOrder.Default,
    val showPrimaryArtistSubtitle: Boolean = false,
    val sourceKeyPrefix: String = "overlay",
    val cardCornerRadius: Dp = 10.dp,
    val isDarkSurface: Boolean = false,
    val primaryInk: Color = Color.Unspecified,
    val secondaryInk: Color = Color.Unspecified,
    val artworkBorder: Color = Color.Unspecified,
)

@Immutable data class ArtistAlbumCardActions(
    val onOpenAlbum: (Album) -> Unit,
    val onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    val onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    val onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    val onOpenSectionAll: (ArtistUiSectionKind) -> Unit,
    val onLoadMoreAlbums: (() -> Unit)? = null,
)

@Immutable internal data class ArtistSharedShellState(
    val artist: Artist? = null,
    val artistKey: String? = null,
    val isPluginSource: Boolean = false,
    val customArtistImagePath: String? = null,
    val selectedSortOrder: ArtistAlbumSortOrder = ArtistAlbumSortOrder.Default,
    val sortedAlbums: ImmutableList<Album> = persistentListOf(),
    val heroPlayableAlbums: ImmutableList<Album> = persistentListOf(),
    val displayedSongs: ImmutableList<Song> = persistentListOf(),
    val canPlay: Boolean = false,
    val isFavorite: Boolean = false,
    val canToggleFavorite: Boolean = false,
    val canShare: Boolean = false,
    val activeGlassBackdrop: LiquidBackdrop,
    val topBarMaxRecordHeightProvider: () -> Int,
    val artistTopChromeKey: AlbumZoomTopChromeKey,
    val bottomClearance: Dp = 0.dp,
    val isNavTransitioning: Boolean = false,
    val hasActiveOverlay: Boolean = false,
    val songsRailListState: LazyListState,
)

@Immutable internal data class ArtistSharedShellActions(
    val onBack: () -> Unit,
    val onPrimaryPlay: () -> Unit,
    val onShuffle: () -> Unit,
    val onToggleFavorite: (() -> Unit)? = null,
    val onShareArtist: (() -> Unit)? = null,
    val onPickCustomPhoto: () -> Unit,
    val onResetCustomPhoto: () -> Unit,
    val onSelectSortOrder: (ArtistAlbumSortOrder) -> Unit,
    val onOpenFullList: (ArtistFullListDestination) -> Unit,
    val onOpenFullBiography: () -> Unit,
    val onOpenSimilarArtist: ((Artist) -> Unit)? = null,
    val onPlaylistClick: (Playlist) -> Unit = {},
    val onLoadMorePluginSection: (String) -> Unit = {},
    val onRetryPluginSection: (String) -> Unit = {},
    val onRetryPluginSections: () -> Unit = {},
    val onRetry: (() -> Unit)? = null,
    val onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
)
