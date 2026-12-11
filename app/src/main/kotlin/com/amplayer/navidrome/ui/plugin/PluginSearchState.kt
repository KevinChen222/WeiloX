package com.amplayer.navidrome.ui.plugin

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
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
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Pure in-memory paginated search state for active plugin sources (zero Room writes).
 */
@Immutable
data class PluginSearchUiState(
    val query: String = "",
    val activeType: PluginSearchType = PluginSearchType.SONG,
    val supportedTypes: ImmutableSet<PluginSearchType> = DEFAULT_PLUGIN_SEARCH_TYPES,
    val songs: ImmutableList<Song> = persistentListOf(),
    val albums: ImmutableList<Album> = persistentListOf(),
    val artists: ImmutableList<Artist> = persistentListOf(),
    val playlists: ImmutableList<Playlist> = persistentListOf(),
    val songsPage: Int = 0,
    val albumsPage: Int = 0,
    val artistsPage: Int = 0,
    val playlistsPage: Int = 0,
    val songsEnd: Boolean = false,
    val albumsEnd: Boolean = false,
    val artistsEnd: Boolean = false,
    val playlistsEnd: Boolean = false,
    val isLoadingInitial: Boolean = false,
    val isLoadingMore: Boolean = false,
    val errorMessage: String? = null,
    val errorRemediation: PluginErrorRemediation? = null,
    val supportsSuggestions: Boolean = false,
    val suggestions: ImmutableList<String> = persistentListOf(),
    val suggestionsQuery: String = "",
    val isLoadingSuggestions: Boolean = false,
) {
    fun pageFor(type: PluginSearchType): Int = when (type) {
        PluginSearchType.SONG -> songsPage
        PluginSearchType.ALBUM -> albumsPage
        PluginSearchType.ARTIST -> artistsPage
        PluginSearchType.PLAYLIST -> playlistsPage
    }

    fun isEndFor(type: PluginSearchType): Boolean = when (type) {
        PluginSearchType.SONG -> songsEnd
        PluginSearchType.ALBUM -> albumsEnd
        PluginSearchType.ARTIST -> artistsEnd
        PluginSearchType.PLAYLIST -> playlistsEnd
    }

    fun isCurrentTabEmpty(): Boolean = when (activeType) {
        PluginSearchType.SONG -> songs.isEmpty()
        PluginSearchType.ALBUM -> albums.isEmpty()
        PluginSearchType.ARTIST -> artists.isEmpty()
        PluginSearchType.PLAYLIST -> playlists.isEmpty()
    }

    fun hasLoadedCurrentTab(): Boolean = pageFor(activeType) > 0

    fun mergePage(result: PluginSearchResult): PluginSearchUiState = when (result.type) {
        PluginSearchType.SONG -> {
            val merged = if (result.page <= 1) {
                result.songs
            } else {
                (songs + result.songs).distinctBy { it.id }.toImmutableList()
            }
            copy(
                songs = merged,
                songsPage = result.page,
                songsEnd = result.isEnd || result.songs.isEmpty(),
                isLoadingInitial = false,
                isLoadingMore = false,
                errorMessage = null,
                errorRemediation = null,
            )
        }

        PluginSearchType.ALBUM -> {
            val merged = if (result.page <= 1) {
                result.albums
            } else {
                (albums + result.albums).distinctBy { it.id }.toImmutableList()
            }
            copy(
                albums = merged,
                albumsPage = result.page,
                albumsEnd = result.isEnd || result.albums.isEmpty(),
                isLoadingInitial = false,
                isLoadingMore = false,
                errorMessage = null,
                errorRemediation = null,
            )
        }

        PluginSearchType.ARTIST -> {
            val merged = if (result.page <= 1) {
                result.artists
            } else {
                (artists + result.artists).distinctBy { it.id }.toImmutableList()
            }
            copy(
                artists = merged,
                artistsPage = result.page,
                artistsEnd = result.isEnd || result.artists.isEmpty(),
                isLoadingInitial = false,
                isLoadingMore = false,
                errorMessage = null,
                errorRemediation = null,
            )
        }

        PluginSearchType.PLAYLIST -> {
            val merged = if (result.page <= 1) {
                result.playlists
            } else {
                (playlists + result.playlists).distinctBy { it.id }.toImmutableList()
            }
            copy(
                playlists = merged,
                playlistsPage = result.page,
                playlistsEnd = result.isEnd || result.playlists.isEmpty(),
                isLoadingInitial = false,
                isLoadingMore = false,
                errorMessage = null,
                errorRemediation = null,
            )
        }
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
internal fun PluginHomeShelfFeed.toListenNowSectionsState(): ListenNowSectionsState {
    val baseSections = sections
        .filterNot { it.isEmpty }
        .map { section ->
            val normalizedId = if (section.id.startsWith("plugin_")) section.id else "plugin_${section.id}"
            HomeSectionSpec(
                id = normalizedId,
                title = section.title,
                items = section.items.map { it.toHomeShelfItem() }.toImmutableList(),
                testTagPrefix = "${normalizedId}_",
            )
        }

    val hasDailyPlaylistsSection = baseSections.any {
        it.id == "plugin_daily_playlists" || it.title == "每日推荐歌单"
    }
    val mappedSections = buildList {
        if (dailyRecommendPlaylists.isNotEmpty() && !hasDailyPlaylistsSection) {
            add(
                HomeSectionSpec(
                    id = "plugin_daily_playlists",
                    title = "每日推荐歌单",
                    items = dailyRecommendPlaylists.toHomePlaylistShelfItems(eyebrow = ""),
                    testTagPrefix = "plugin_daily_playlists_",
                ),
            )
        }
        addAll(baseSections)
    }.toImmutableList()

    val explicitHero = heroItems.map { it.toHomeShelfItem() }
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

internal fun PluginShelfItem.toHomeShelfItem(): HomeShelfItem = when (this) {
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
}
