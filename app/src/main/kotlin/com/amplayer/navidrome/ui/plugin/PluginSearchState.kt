package com.amplayer.navidrome.ui.plugin

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.ui.HomeSectionSpec
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.ListenNowLoader
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.sanitizeHeroCardEyebrow
import com.amplayer.navidrome.ui.toHomePlaylistShelfItems
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap

/**
 * Top-level tab rendered in plugin Search: built-in categories (`歌曲`, `专辑`, `艺人`, `歌单`,
 * unified `播客` covering shows + episodes) plus declarative plugin [PluginCustomSearchTab]s.
 */
@Immutable
sealed interface PluginSearchTopTab {
    val key: String
    val testTagSuffix: String

    @Immutable
    data class BuiltIn(val type: PluginSearchType) : PluginSearchTopTab {
        override val key: String get() = "builtin:${type.name}"
        override val testTagSuffix: String get() = type.name.lowercase()
    }

    @Immutable
    data object PodcastGroup : PluginSearchTopTab {
        override val key: String get() = "builtin:podcast"
        override val testTagSuffix: String get() = "podcast"
    }

    @Immutable
    data class Custom(val tab: PluginCustomSearchTab) : PluginSearchTopTab {
        override val key: String get() = "custom:${tab.id}"
        override val testTagSuffix: String get() = "custom_${tab.id}"
    }
}

/**
 * Resolves the ordered top-level Search tabs for an active plugin:
 * `歌曲`, `专辑`, `艺人`, `歌单`, unified `播客` (when either `PODCAST` or `PODCAST_EPISODE` is
 * supported), followed by any declarative [customTabs].
 */
internal fun resolvePluginSearchTopTabs(
    supportedTypes: Set<PluginSearchType>,
    customTabs: List<PluginCustomSearchTab>,
): ImmutableList<PluginSearchTopTab> {
    val result = ArrayList<PluginSearchTopTab>(5 + customTabs.size)
    val builtInBase = listOf(
        PluginSearchType.SONG,
        PluginSearchType.ALBUM,
        PluginSearchType.ARTIST,
        PluginSearchType.PLAYLIST,
    )
    for (type in builtInBase) {
        if (type in supportedTypes) {
            result.add(PluginSearchTopTab.BuiltIn(type))
        }
    }
    if (PluginSearchType.PODCAST in supportedTypes || PluginSearchType.PODCAST_EPISODE in supportedTypes) {
        result.add(PluginSearchTopTab.PodcastGroup)
    }
    if (result.isEmpty()) {
        builtInBase.forEach { result.add(PluginSearchTopTab.BuiltIn(it)) }
    }
    for (tab in customTabs) {
        result.add(PluginSearchTopTab.Custom(tab))
    }
    return result.toImmutableList()
}

/**
 * Paginated result cache for a single declarative [PluginCustomSearchTab].
 */
@Immutable
data class PluginCustomSearchTabResultState(
    val songs: ImmutableList<Song> = persistentListOf(),
    val albums: ImmutableList<Album> = persistentListOf(),
    val artists: ImmutableList<Artist> = persistentListOf(),
    val playlists: ImmutableList<Playlist> = persistentListOf(),
    val podcasts: ImmutableList<Podcast> = persistentListOf(),
    val page: Int = 0,
    val isEnd: Boolean = false,
) {
    fun isEmptyFor(itemType: PluginItemType): Boolean = when (itemType) {
        PluginItemType.SONG, PluginItemType.PODCAST_EPISODE -> songs.isEmpty()
        PluginItemType.ALBUM -> albums.isEmpty()
        PluginItemType.ARTIST -> artists.isEmpty()
        PluginItemType.PLAYLIST -> playlists.isEmpty()
        PluginItemType.PODCAST -> podcasts.isEmpty()
    }

    fun merge(
        itemType: PluginItemType,
        result: PluginSearchResult,
    ): PluginCustomSearchTabResultState {
        val nextSongs = when (itemType) {
            PluginItemType.SONG, PluginItemType.PODCAST_EPISODE -> if (result.page <= 1) {
                result.songs
            } else {
                (songs + result.songs).distinctBy { it.id }.toImmutableList()
            }
            else -> songs
        }
        val nextAlbums = if (itemType == PluginItemType.ALBUM) {
            if (result.page <= 1) result.albums else (albums + result.albums).distinctBy { it.id }.toImmutableList()
        } else {
            albums
        }
        val nextArtists = if (itemType == PluginItemType.ARTIST) {
            if (result.page <= 1) result.artists else (artists + result.artists).distinctBy { it.id }.toImmutableList()
        } else {
            artists
        }
        val nextPlaylists = if (itemType == PluginItemType.PLAYLIST) {
            if (result.page <= 1) result.playlists else (playlists + result.playlists).distinctBy { it.id }.toImmutableList()
        } else {
            playlists
        }
        val nextPodcasts = if (itemType == PluginItemType.PODCAST) {
            if (result.page <= 1) result.podcasts else (podcasts + result.podcasts).distinctBy { it.id }.toImmutableList()
        } else {
            podcasts
        }
        val (incomingEmpty, addedCount) = when (itemType) {
            PluginItemType.SONG, PluginItemType.PODCAST_EPISODE ->
                result.songs.isEmpty() to (nextSongs.size - if (result.page <= 1) 0 else songs.size)
            PluginItemType.ALBUM ->
                result.albums.isEmpty() to (nextAlbums.size - if (result.page <= 1) 0 else albums.size)
            PluginItemType.ARTIST ->
                result.artists.isEmpty() to (nextArtists.size - if (result.page <= 1) 0 else artists.size)
            PluginItemType.PLAYLIST ->
                result.playlists.isEmpty() to (nextPlaylists.size - if (result.page <= 1) 0 else playlists.size)
            PluginItemType.PODCAST ->
                result.podcasts.isEmpty() to (nextPodcasts.size - if (result.page <= 1) 0 else podcasts.size)
        }
        val noNewItems = result.page > 1 && addedCount <= 0
        return copy(
            songs = nextSongs,
            albums = nextAlbums,
            artists = nextArtists,
            playlists = nextPlaylists,
            podcasts = nextPodcasts,
            page = result.page,
            isEnd = result.isEnd || incomingEmpty || noNewItems,
        )
    }
}

/**
 * Pure in-memory paginated search state for active plugin sources (zero Room writes).
 */
@Immutable
data class PluginSearchUiState(
    val query: String = "",
    val activeType: PluginSearchType = PluginSearchType.SONG,
    val supportedTypes: ImmutableSet<PluginSearchType> = DEFAULT_PLUGIN_SEARCH_TYPES,
    val customTabs: ImmutableList<PluginCustomSearchTab> = persistentListOf(),
    val activeCustomTabId: String? = null,
    val songs: ImmutableList<Song> = persistentListOf(),
    val albums: ImmutableList<Album> = persistentListOf(),
    val artists: ImmutableList<Artist> = persistentListOf(),
    val playlists: ImmutableList<Playlist> = persistentListOf(),
    val podcasts: ImmutableList<Podcast> = persistentListOf(),
    val podcastEpisodes: ImmutableList<Song> = persistentListOf(),
    val customTabResults: ImmutableMap<String, PluginCustomSearchTabResultState> = persistentMapOf(),
    val songsPage: Int = 0,
    val albumsPage: Int = 0,
    val artistsPage: Int = 0,
    val playlistsPage: Int = 0,
    val podcastsPage: Int = 0,
    val podcastEpisodesPage: Int = 0,
    val songsEnd: Boolean = false,
    val albumsEnd: Boolean = false,
    val artistsEnd: Boolean = false,
    val playlistsEnd: Boolean = false,
    val podcastsEnd: Boolean = false,
    val podcastEpisodesEnd: Boolean = false,
    val isLoadingInitial: Boolean = false,
    val isLoadingMore: Boolean = false,
    val errorMessage: String? = null,
    val errorRemediation: PluginErrorRemediation? = null,
    val supportsSuggestions: Boolean = false,
    val suggestions: ImmutableList<String> = persistentListOf(),
    val suggestionsQuery: String = "",
    val isLoadingSuggestions: Boolean = false,
) {
    val activeCustomTab: PluginCustomSearchTab?
        get() = activeCustomTabId?.let { id -> customTabs.firstOrNull { it.id == id } }

    val supportsPodcastShows: Boolean
        get() = PluginSearchType.PODCAST in supportedTypes

    val supportsPodcastEpisodes: Boolean
        get() = PluginSearchType.PODCAST_EPISODE in supportedTypes

    val supportsAnyPodcastSearch: Boolean
        get() = supportsPodcastShows || supportsPodcastEpisodes

    val supportsBothPodcastSubModes: Boolean
        get() = supportsPodcastShows && supportsPodcastEpisodes

    fun pageFor(type: PluginSearchType): Int = when (type) {
        PluginSearchType.SONG -> songsPage
        PluginSearchType.ALBUM -> albumsPage
        PluginSearchType.ARTIST -> artistsPage
        PluginSearchType.PLAYLIST -> playlistsPage
        PluginSearchType.PODCAST -> podcastsPage
        PluginSearchType.PODCAST_EPISODE -> podcastEpisodesPage
    }

    fun isEndFor(type: PluginSearchType): Boolean = when (type) {
        PluginSearchType.SONG -> songsEnd
        PluginSearchType.ALBUM -> albumsEnd
        PluginSearchType.ARTIST -> artistsEnd
        PluginSearchType.PLAYLIST -> playlistsEnd
        PluginSearchType.PODCAST -> podcastsEnd
        PluginSearchType.PODCAST_EPISODE -> podcastEpisodesEnd
    }

    fun pageForCustomTab(tabId: String): Int =
        customTabResults[tabId]?.page ?: 0

    fun isEndForCustomTab(tabId: String): Boolean =
        customTabResults[tabId]?.isEnd ?: false

    fun currentTabPage(): Int {
        val custom = activeCustomTab
        return if (custom != null) pageForCustomTab(custom.id) else pageFor(activeType)
    }

    fun isCurrentTabEnd(): Boolean {
        val custom = activeCustomTab
        return if (custom != null) isEndForCustomTab(custom.id) else isEndFor(activeType)
    }

    fun isCurrentTabEmpty(): Boolean {
        val custom = activeCustomTab
        if (custom != null) {
            return customTabResults[custom.id]?.isEmptyFor(custom.itemType) ?: true
        }
        return when (activeType) {
            PluginSearchType.SONG -> songs.isEmpty()
            PluginSearchType.ALBUM -> albums.isEmpty()
            PluginSearchType.ARTIST -> artists.isEmpty()
            PluginSearchType.PLAYLIST -> playlists.isEmpty()
            PluginSearchType.PODCAST -> podcasts.isEmpty()
            PluginSearchType.PODCAST_EPISODE -> podcastEpisodes.isEmpty()
        }
    }

    fun hasLoadedCurrentTab(): Boolean = currentTabPage() > 0

    fun mergePage(result: PluginSearchResult): PluginSearchUiState = when (result.type) {
        PluginSearchType.SONG -> {
            val previousCount = if (result.page <= 1) 0 else songs.size
            val merged = if (result.page <= 1) {
                result.songs
            } else {
                (songs + result.songs).distinctBy { it.id }.toImmutableList()
            }
            val noNewItems = result.page > 1 && (merged.size - previousCount) <= 0
            copy(
                songs = merged,
                songsPage = result.page,
                songsEnd = result.isEnd || result.songs.isEmpty() || noNewItems,
                isLoadingInitial = false,
                isLoadingMore = false,
                errorMessage = null,
                errorRemediation = null,
            )
        }

        PluginSearchType.ALBUM -> {
            val previousCount = if (result.page <= 1) 0 else albums.size
            val merged = if (result.page <= 1) {
                result.albums
            } else {
                (albums + result.albums).distinctBy { it.id }.toImmutableList()
            }
            val noNewItems = result.page > 1 && (merged.size - previousCount) <= 0
            copy(
                albums = merged,
                albumsPage = result.page,
                albumsEnd = result.isEnd || result.albums.isEmpty() || noNewItems,
                isLoadingInitial = false,
                isLoadingMore = false,
                errorMessage = null,
                errorRemediation = null,
            )
        }

        PluginSearchType.ARTIST -> {
            val previousCount = if (result.page <= 1) 0 else artists.size
            val merged = if (result.page <= 1) {
                result.artists
            } else {
                (artists + result.artists).distinctBy { it.id }.toImmutableList()
            }
            val noNewItems = result.page > 1 && (merged.size - previousCount) <= 0
            copy(
                artists = merged,
                artistsPage = result.page,
                artistsEnd = result.isEnd || result.artists.isEmpty() || noNewItems,
                isLoadingInitial = false,
                isLoadingMore = false,
                errorMessage = null,
                errorRemediation = null,
            )
        }

        PluginSearchType.PLAYLIST -> {
            val previousCount = if (result.page <= 1) 0 else playlists.size
            val merged = if (result.page <= 1) {
                result.playlists
            } else {
                (playlists + result.playlists).distinctBy { it.id }.toImmutableList()
            }
            val noNewItems = result.page > 1 && (merged.size - previousCount) <= 0
            copy(
                playlists = merged,
                playlistsPage = result.page,
                playlistsEnd = result.isEnd || result.playlists.isEmpty() || noNewItems,
                isLoadingInitial = false,
                isLoadingMore = false,
                errorMessage = null,
                errorRemediation = null,
            )
        }

        PluginSearchType.PODCAST -> {
            val previousCount = if (result.page <= 1) 0 else podcasts.size
            val merged = if (result.page <= 1) {
                result.podcasts
            } else {
                (podcasts + result.podcasts).distinctBy { it.id }.toImmutableList()
            }
            val noNewItems = result.page > 1 && (merged.size - previousCount) <= 0
            copy(
                podcasts = merged,
                podcastsPage = result.page,
                podcastsEnd = result.isEnd || result.podcasts.isEmpty() || noNewItems,
                isLoadingInitial = false,
                isLoadingMore = false,
                errorMessage = null,
                errorRemediation = null,
            )
        }

        PluginSearchType.PODCAST_EPISODE -> {
            val previousCount = if (result.page <= 1) 0 else podcastEpisodes.size
            val merged = if (result.page <= 1) {
                result.songs
            } else {
                (podcastEpisodes + result.songs).distinctBy { it.id }.toImmutableList()
            }
            val noNewItems = result.page > 1 && (merged.size - previousCount) <= 0
            copy(
                podcastEpisodes = merged,
                podcastEpisodesPage = result.page,
                podcastEpisodesEnd = result.isEnd || result.songs.isEmpty() || noNewItems,
                isLoadingInitial = false,
                isLoadingMore = false,
                errorMessage = null,
                errorRemediation = null,
            )
        }
    }

    fun mergeCustomTabPage(
        tab: PluginCustomSearchTab,
        result: PluginSearchResult,
    ): PluginSearchUiState {
        val currentBucket = customTabResults[tab.id] ?: PluginCustomSearchTabResultState()
        val updatedBucket = currentBucket.merge(tab.itemType, result)
        return copy(
            customTabResults = (customTabResults + (tab.id to updatedBucket)).toImmutableMap(),
            isLoadingInitial = false,
            isLoadingMore = false,
            errorMessage = null,
            errorRemediation = null,
        )
    }

    val displayedSuggestions: ImmutableList<String>
        get() {
            if (!supportsSuggestions) return persistentListOf()
            val trimmedQuery = query.trim()
            if (trimmedQuery.isEmpty()) return persistentListOf()
            if (suggestionsQuery.isNotBlank() && !suggestionsQuery.trim().equals(trimmedQuery, ignoreCase = true)) {
                return persistentListOf()
            }
            return filterPluginSearchSuggestions(query = trimmedQuery, suggestions = suggestions)
        }

    companion object {
        val DEFAULT_PLUGIN_SEARCH_TYPES: ImmutableSet<PluginSearchType> = persistentSetOf(
            PluginSearchType.SONG,
            PluginSearchType.ALBUM,
            PluginSearchType.ARTIST,
            PluginSearchType.PLAYLIST,
        )
    }
}

/**
 * Normalizes and deduplicates plugin search suggestions, omitting blank entries and exact
 * case-insensitive duplicates of the current [query].
 */
internal fun filterPluginSearchSuggestions(
    query: String,
    suggestions: List<String>,
    maxCount: Int = 10,
): ImmutableList<String> {
    if (suggestions.isEmpty() || maxCount <= 0) return persistentListOf()
    val normalizedQuery = query.trim().lowercase()
    val seen = LinkedHashSet<String>()
    val result = ArrayList<String>(minOf(suggestions.size, maxCount))
    for (raw in suggestions) {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) continue
        val key = cleaned.lowercase()
        if (key == normalizedQuery) continue
        if (seen.add(key)) {
            result += cleaned
            if (result.size >= maxCount) break
        }
    }
    return result.toImmutableList()
}

/**
 * Pure mapper translating a plugin's [PluginHomeShelfFeed] directly into WeiloX's native
 * [ListenNowSectionsState] (`heroItems` + `customSections`) so Home layout & motion stay 100%
 * unchanged across Subsonic, Local Folder, and Plugin sources.
 */
internal fun PluginHomeShelfFeed.toListenNowSectionsState(
    fallbackServerId: ServerId? = null,
    dailyPlaylistsTitle: String = "Daily Recommended Playlists",
): ListenNowSectionsState {
    val baseSections = sections
        .filterNot { it.isEmpty }
        .map { section ->
            val normalizedId = if (section.id.startsWith("plugin_")) section.id else "plugin_${section.id}"
            HomeSectionSpec(
                id = normalizedId,
                title = section.title,
                items = section.items.map { it.toHomeShelfItem(fallbackServerId) }.toImmutableList(),
                testTagPrefix = "${normalizedId}_",
                subtitle = section.subtitle?.trim()?.takeIf { it.isNotEmpty() },
            )
        }

    val hasDailyPlaylistsSection = baseSections.any {
        it.id == "plugin_daily_playlists" || it.title.equals(dailyPlaylistsTitle, ignoreCase = true)
    }
    val mappedSections = buildList {
        if (dailyRecommendPlaylists.isNotEmpty() && !hasDailyPlaylistsSection) {
            add(
                HomeSectionSpec(
                    id = "plugin_daily_playlists",
                    title = dailyPlaylistsTitle,
                    items = dailyRecommendPlaylists.toHomePlaylistShelfItems(eyebrow = ""),
                    testTagPrefix = "plugin_daily_playlists_",
                ),
            )
        }
        addAll(baseSections)
    }.toImmutableList()

    val explicitHero = heroItems.map { it.toHomeShelfItem(fallbackServerId) }
    val resolvedHero = when {
        explicitHero.isNotEmpty() -> {
            if (dailyRecommendPlaylists.isEmpty()) {
                explicitHero
            } else {
                val dailyHero = dailyRecommendPlaylists
                    .take(ListenNowLoader.HOME_HERO_LIMIT)
                    .toHomePlaylistShelfItems(eyebrow = "")
                val existingKeys = explicitHero.mapTo(HashSet(explicitHero.size)) { it.stableKey }
                val missingDaily = dailyHero.filterNot { it.stableKey in existingKeys }
                if (missingDaily.isEmpty()) explicitHero else missingDaily + explicitHero
            }
        }
        dailyRecommendPlaylists.isNotEmpty() -> {
            (
                dailyRecommendPlaylists.take(ListenNowLoader.HOME_HERO_LIMIT).toHomePlaylistShelfItems(eyebrow = "") +
                    mappedSections.asSequence().flatMap { it.items.asSequence() }
                )
                .distinctBy { it.stableKey }
                .take(ListenNowLoader.HOME_HERO_LIMIT)
                .toList()
        }
        else -> {
            mappedSections
                .asSequence()
                .flatMap { it.items.asSequence() }
                .distinctBy { it.stableKey }
                .take(ListenNowLoader.HOME_HERO_LIMIT)
                .toList()
        }
    }.toImmutableList()

    return ListenNowSectionsState(
        heroItems = resolvedHero,
        customSections = mappedSections,
    )
}

internal fun PluginShelfItem.toHomeShelfItem(
    fallbackServerId: ServerId? = null,
): HomeShelfItem = when (this) {
    is PluginShelfItem.AlbumItem -> HomeShelfItem.Album(
        album = album,
        eyebrow = sanitizeHeroCardEyebrow(eyebrow).ifEmpty {
            album.primaryGenre?.uppercase() ?: HomeShelfItem.DEFAULT_ALBUM_EYEBROW
        },
    )

    is PluginShelfItem.PlaylistItem -> HomeShelfItem.Playlist(
        playlist = playlist,
        eyebrow = sanitizeHeroCardEyebrow(eyebrow),
        subtitleOverride = subtitleOverride,
    )

    is PluginShelfItem.PodcastItem -> {
        val resolvedServer = podcast.serverId ?: fallbackServerId ?: ServerId("plugin:unknown")
        val normalizedPodcast = if (podcast.serverId == null && fallbackServerId != null) {
            podcast.copy(serverId = fallbackServerId)
        } else {
            podcast
        }
        HomeShelfItem.Podcast(
            podcast = normalizedPodcast,
            serverId = resolvedServer,
            eyebrow = sanitizeHeroCardEyebrow(eyebrow),
            subtitleOverride = subtitleOverride,
        )
    }

    is PluginShelfItem.SongItem -> HomeShelfItem.SongItem(
        song = song,
        eyebrow = sanitizeHeroCardEyebrow(eyebrow),
        subtitleOverride = subtitleOverride,
    )

    is PluginShelfItem.ArtistItem -> HomeShelfItem.ArtistItem(
        artist = artist,
        eyebrow = sanitizeHeroCardEyebrow(eyebrow),
        subtitleOverride = subtitleOverride,
    )
}
