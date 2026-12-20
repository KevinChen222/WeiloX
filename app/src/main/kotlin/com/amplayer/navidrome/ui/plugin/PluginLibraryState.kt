package com.amplayer.navidrome.ui.plugin

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isCacheTimestampFresh
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCustomSectionPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.ui.HomeSectionSpec
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.ListenNowSectionsState
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet

/**
 * Unified immutable pagination slice for plugin-backed lists with built-in duplicate-page
 * termination (`page > 1 && addedCount <= 0 -> isEnd = true`), SWR timestamp tracking, and
 * structured error + remediation state.
 */
@Immutable
data class PluginPaginatedSlice<T>(
    val items: ImmutableList<T> = persistentListOf(),
    val page: Int = 0,
    val isEnd: Boolean = true,
    val isLoading: Boolean = false,
    val savedAtMs: Long = 0L,
    val errorMessage: String? = null,
    val errorRemediation: PluginErrorRemediation? = null,
) {
    val hasMore: Boolean
        get() = !isEnd && page > 0

    fun isFresh(nowEpochMs: Long, ttlMs: Long): Boolean =
        page > 0 && isCacheTimestampFresh(savedAtMs, nowEpochMs, ttlMs)

    fun withLoading(clearError: Boolean = true): PluginPaginatedSlice<T> = copy(
        isLoading = true,
        errorMessage = if (clearError) null else errorMessage,
        errorRemediation = if (clearError) null else errorRemediation,
    )

    fun withError(
        message: String,
        remediation: PluginErrorRemediation?,
    ): PluginPaginatedSlice<T> = copy(
        isLoading = false,
        errorMessage = message,
        errorRemediation = remediation,
    )

    fun mergePage(
        pageNumber: Int,
        incoming: List<T>,
        incomingIsEnd: Boolean,
        keySelector: (T) -> String,
        savedAtEpochMs: Long? = null,
    ): PluginPaginatedSlice<T> {
        val previousCount = if (pageNumber <= 1) 0 else items.size
        val merged = if (pageNumber <= 1) {
            incoming.distinctBy(keySelector).toImmutableList()
        } else {
            (items + incoming).distinctBy(keySelector).toImmutableList()
        }
        val addedCount = merged.size - previousCount
        val reachedEnd = incomingIsEnd ||
            (pageNumber > 1 && (incoming.isEmpty() || addedCount <= 0))
        return copy(
            items = merged,
            page = pageNumber,
            isEnd = reachedEnd,
            isLoading = false,
            savedAtMs = savedAtEpochMs ?: savedAtMs,
            errorMessage = null,
            errorRemediation = null,
        )
    }
}

/**
 * Paginated in-memory cache state for a single plugin-declared custom Library section
 * (`getLibrarySectionItems(section, page)`).
 */
@Immutable
data class PluginCustomLibrarySectionState(
    val songs: ImmutableList<Song> = persistentListOf(),
    val albums: ImmutableList<Album> = persistentListOf(),
    val artists: ImmutableList<Artist> = persistentListOf(),
    val playlists: ImmutableList<Playlist> = persistentListOf(),
    val podcasts: ImmutableList<Podcast> = persistentListOf(),
    val page: Int = 0,
    val isEnd: Boolean = true,
    val totalCount: Int? = null,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val errorRemediation: PluginErrorRemediation? = null,
) {
    fun itemCountFor(itemType: PluginItemType): Int = when (itemType) {
        PluginItemType.SONG, PluginItemType.PODCAST_EPISODE -> songs.size
        PluginItemType.ALBUM -> albums.size
        PluginItemType.ARTIST -> artists.size
        PluginItemType.PLAYLIST -> playlists.size
        PluginItemType.PODCAST -> podcasts.size
    }

    fun isEmptyFor(itemType: PluginItemType): Boolean = itemCountFor(itemType) == 0

    fun displayCountFor(itemType: PluginItemType): Int =
        maxOf(totalCount ?: 0, itemCountFor(itemType))

    fun merge(
        itemType: PluginItemType,
        pageResult: PluginCustomSectionPage,
    ): PluginCustomLibrarySectionState {
        val nextSongs = when (itemType) {
            PluginItemType.SONG, PluginItemType.PODCAST_EPISODE -> if (pageResult.page <= 1) {
                pageResult.songs.distinctBy { it.id }.toImmutableList()
            } else {
                (songs + pageResult.songs).distinctBy { it.id }.toImmutableList()
            }
            else -> songs
        }
        val nextAlbums = if (itemType == PluginItemType.ALBUM) {
            if (pageResult.page <= 1) {
                pageResult.albums.distinctBy { it.id }.toImmutableList()
            } else {
                (albums + pageResult.albums).distinctBy { it.id }.toImmutableList()
            }
        } else {
            albums
        }
        val nextArtists = if (itemType == PluginItemType.ARTIST) {
            if (pageResult.page <= 1) {
                pageResult.artists.distinctBy { it.id }.toImmutableList()
            } else {
                (artists + pageResult.artists).distinctBy { it.id }.toImmutableList()
            }
        } else {
            artists
        }
        val nextPlaylists = if (itemType == PluginItemType.PLAYLIST) {
            if (pageResult.page <= 1) {
                pageResult.playlists.distinctBy { it.id }.toImmutableList()
            } else {
                (playlists + pageResult.playlists).distinctBy { it.id }.toImmutableList()
            }
        } else {
            playlists
        }
        val nextPodcasts = if (itemType == PluginItemType.PODCAST) {
            if (pageResult.page <= 1) {
                pageResult.podcasts.distinctBy { it.id }.toImmutableList()
            } else {
                (podcasts + pageResult.podcasts).distinctBy { it.id }.toImmutableList()
            }
        } else {
            podcasts
        }
        val prevCount = itemCountFor(itemType)
        val newCount = when (itemType) {
            PluginItemType.SONG, PluginItemType.PODCAST_EPISODE -> nextSongs.size
            PluginItemType.ALBUM -> nextAlbums.size
            PluginItemType.ARTIST -> nextArtists.size
            PluginItemType.PLAYLIST -> nextPlaylists.size
            PluginItemType.PODCAST -> nextPodcasts.size
        }
        val addedCount = newCount - prevCount
        return copy(
            songs = nextSongs,
            albums = nextAlbums,
            artists = nextArtists,
            playlists = nextPlaylists,
            podcasts = nextPodcasts,
            page = pageResult.page,
            isEnd = pageResult.isEnd ||
                (pageResult.page > 1 && (pageResult.isEmpty || addedCount <= 0)),
            totalCount = pageResult.totalCount ?: totalCount,
            isLoading = false,
            errorMessage = null,
            errorRemediation = null,
        )
    }
}

/**
 * Pure in-memory, session-scoped account library, podcasts, resume progress & flexible extension
 * state for an active plugin source. Cleared automatically on source switch and reloaded on
 * `PluginManager.authRevision` changes, with strictly zero writes to Room catalog tables.
 */
@Immutable
data class PluginLibraryState(
    val serverId: ServerId? = null,
    val authRevision: Long = 0L,
    val isLoggedIn: Boolean = false,
    val supportsUserAuth: Boolean = false,
    val capabilities: SourceCapabilities = SourceCapabilities(),
    val likedPlaylist: Playlist? = null,
    val createdPlaylists: ImmutableList<Playlist> = persistentListOf(),
    val subscribedPlaylists: ImmutableList<Playlist> = persistentListOf(),
    val playlistsPage: Int = 0,
    val playlistsEnd: Boolean = true,
    val isLoadingPlaylists: Boolean = false,
    val savedAlbums: ImmutableList<Album> = persistentListOf(),
    val albumsPage: Int = 0,
    val albumsEnd: Boolean = true,
    val isLoadingAlbums: Boolean = false,
    val followedArtists: ImmutableList<Artist> = persistentListOf(),
    val sortedFollowedArtists: ImmutableList<Artist> = persistentListOf(),
    val followedArtistLetterMap: ImmutableMap<Char, Int> = persistentMapOf(),
    val artistsPage: Int = 0,
    val artistsEnd: Boolean = true,
    val isLoadingArtists: Boolean = false,
    val likedSongs: ImmutableList<Song> = persistentListOf(),
    val likedSongIds: ImmutableSet<String> = persistentSetOf(),
    val likedSongsPage: Int = 0,
    val likedSongsEnd: Boolean = true,
    val isLoadingLikedSongs: Boolean = false,
    val hasLoadedLikedSongIds: Boolean = false,
    val subscribedPodcasts: ImmutableList<Podcast> = persistentListOf(),
    val subscribedPodcastsPage: Int = 0,
    val subscribedPodcastsEnd: Boolean = true,
    val isLoadingSubscribedPodcasts: Boolean = false,
    val subscribedPodcastsSavedAtMs: Long = 0L,
    val podcastSubscribedOverrides: ImmutableMap<String, Boolean> = persistentMapOf(),
    val recommendPodcasts: ImmutableList<Podcast> = persistentListOf(),
    val recommendPodcastsPage: Int = 0,
    val recommendPodcastsEnd: Boolean = true,
    val isLoadingRecommendPodcasts: Boolean = false,
    val librarySections: ImmutableList<PluginLibrarySectionSpec> = persistentListOf(),
    val hiddenLibraryCategories: ImmutableList<String> = persistentListOf(),
    val customSections: ImmutableMap<String, PluginCustomLibrarySectionState> = persistentMapOf(),
    val episodeResumeMap: ImmutableMap<String, EpisodeResumeProgress> = persistentMapOf(),
    val recentSongs: ImmutableList<Song> = persistentListOf(),
    val recentlyPlayedItems: ImmutableList<HomeShelfItem> = persistentListOf(),
    val hasLoadedRecent: Boolean = false,
    val isLoadingRecent: Boolean = false,
    val dailySongs: PluginDailyRecommendSongs? = null,
    val hasLoadedDailySongs: Boolean = false,
    val isLoadingDailySongs: Boolean = false,
    val dailySongsSavedAtMs: Long = 0L,
    val playlistsSavedAtMs: Long = 0L,
    val savedAlbumsSavedAtMs: Long = 0L,
    val followedArtistsSavedAtMs: Long = 0L,
    val likedSongsSavedAtMs: Long = 0L,
    val playlistSavedOverrides: ImmutableMap<String, Boolean> = persistentMapOf(),
    val playlistsError: String? = null,
    val playlistsRemediation: PluginErrorRemediation? = null,
    val savedAlbumsError: String? = null,
    val savedAlbumsRemediation: PluginErrorRemediation? = null,
    val followedArtistsError: String? = null,
    val followedArtistsRemediation: PluginErrorRemediation? = null,
    val likedSongsError: String? = null,
    val likedSongsRemediation: PluginErrorRemediation? = null,
    val subscribedPodcastsError: String? = null,
    val subscribedPodcastsRemediation: PluginErrorRemediation? = null,
    val recommendPodcastsError: String? = null,
    val recommendPodcastsRemediation: PluginErrorRemediation? = null,
    val dailySongsError: String? = null,
    val dailySongsRemediation: PluginErrorRemediation? = null,
) {
    val savedAlbumsSlice: PluginPaginatedSlice<Album>
        get() = PluginPaginatedSlice(
            items = savedAlbums,
            page = albumsPage,
            isEnd = albumsEnd,
            isLoading = isLoadingAlbums,
            savedAtMs = savedAlbumsSavedAtMs,
            errorMessage = savedAlbumsError,
            errorRemediation = savedAlbumsRemediation,
        )

    val followedArtistsSlice: PluginPaginatedSlice<Artist>
        get() = PluginPaginatedSlice(
            items = followedArtists,
            page = artistsPage,
            isEnd = artistsEnd,
            isLoading = isLoadingArtists,
            savedAtMs = followedArtistsSavedAtMs,
            errorMessage = followedArtistsError,
            errorRemediation = followedArtistsRemediation,
        )

    val likedSongsSlice: PluginPaginatedSlice<Song>
        get() = PluginPaginatedSlice(
            items = likedSongs,
            page = likedSongsPage,
            isEnd = likedSongsEnd,
            isLoading = isLoadingLikedSongs,
            savedAtMs = likedSongsSavedAtMs,
            errorMessage = likedSongsError,
            errorRemediation = likedSongsRemediation,
        )

    val subscribedPodcastsSlice: PluginPaginatedSlice<Podcast>
        get() = PluginPaginatedSlice(
            items = subscribedPodcasts,
            page = subscribedPodcastsPage,
            isEnd = subscribedPodcastsEnd,
            isLoading = isLoadingSubscribedPodcasts,
            savedAtMs = subscribedPodcastsSavedAtMs,
            errorMessage = subscribedPodcastsError,
            errorRemediation = subscribedPodcastsRemediation,
        )

    val recommendPodcastsSlice: PluginPaginatedSlice<Podcast>
        get() = PluginPaginatedSlice(
            items = recommendPodcasts,
            page = recommendPodcastsPage,
            isEnd = recommendPodcastsEnd,
            isLoading = isLoadingRecommendPodcasts,
            errorMessage = recommendPodcastsError,
            errorRemediation = recommendPodcastsRemediation,
        )
    val recentAccountPlaylists: ImmutableList<Playlist>
        get() = buildList {
            addAll(createdPlaylists)
            addAll(subscribedPlaylists)
            likedPlaylist?.let { add(it) }
        }.distinctBy { it.id }.toImmutableList()

    val favoriteCustomSections: ImmutableList<PluginLibrarySectionSpec>
        get() = librarySections.filter { it.showInFavorites }.toImmutableList()

    val supportsPodcastFeature: Boolean
        get() = capabilities.supportsPodcasts ||
            capabilities.supportsUserSubscribedPodcasts ||
            capabilities.supportsRecommendPodcasts

    fun isDailySongsFresh(nowEpochMs: Long, ttlMs: Long): Boolean =
        dailySongs != null && isCacheTimestampFresh(dailySongsSavedAtMs, nowEpochMs, ttlMs)

    fun isPlaylistsFresh(nowEpochMs: Long, ttlMs: Long): Boolean =
        playlistsPage > 0 && isCacheTimestampFresh(playlistsSavedAtMs, nowEpochMs, ttlMs)

    fun isSavedAlbumsFresh(nowEpochMs: Long, ttlMs: Long): Boolean =
        albumsPage > 0 && isCacheTimestampFresh(savedAlbumsSavedAtMs, nowEpochMs, ttlMs)

    fun isFollowedArtistsFresh(nowEpochMs: Long, ttlMs: Long): Boolean =
        artistsPage > 0 && isCacheTimestampFresh(followedArtistsSavedAtMs, nowEpochMs, ttlMs)

    fun isLikedSongsFresh(nowEpochMs: Long, ttlMs: Long): Boolean =
        likedSongsPage > 0 && isCacheTimestampFresh(likedSongsSavedAtMs, nowEpochMs, ttlMs)

    fun isSubscribedPodcastsFresh(nowEpochMs: Long, ttlMs: Long): Boolean =
        subscribedPodcastsPage > 0 && isCacheTimestampFresh(subscribedPodcastsSavedAtMs, nowEpochMs, ttlMs)

    fun withRecentlyPlayedItem(
        item: HomeShelfItem,
        maxItems: Int = MAX_RECENTLY_PLAYED_ITEMS,
    ): PluginLibraryState {
        val merged = (listOf(item) + recentlyPlayedItems.filterNot { it.stableKey == item.stableKey })
            .take(maxItems)
            .toImmutableList()
        return if (merged == recentlyPlayedItems) this else copy(recentlyPlayedItems = merged)
    }

    fun withRecentlyPlayedItems(
        persistedItems: List<HomeShelfItem>,
        maxItems: Int = MAX_RECENTLY_PLAYED_ITEMS,
    ): PluginLibraryState {
        if (persistedItems.isEmpty()) return this
        val merged = (recentlyPlayedItems + persistedItems)
            .distinctBy { it.stableKey }
            .take(maxItems)
            .toImmutableList()
        return if (merged == recentlyPlayedItems) this else copy(recentlyPlayedItems = merged)
    }

    val totalPlaylistCount: Int
        get() = (if (likedPlaylist != null) 1 else 0) + createdPlaylists.size + subscribedPlaylists.size

    val effectiveLikedSongCount: Int
        get() = maxOf(likedSongs.size, likedSongIds.size, likedPlaylist?.songCount ?: 0)

    val totalStarredCount: Int
        get() = effectiveLikedSongCount + savedAlbums.size + followedArtists.size + subscribedPodcasts.size

    val hasAnyAccountPlaylists: Boolean
        get() = likedPlaylist != null || createdPlaylists.isNotEmpty() || subscribedPlaylists.isNotEmpty()

    val showSignInPrompt: Boolean
        get() = supportsUserAuth && !isLoggedIn

    fun isSongLiked(songId: String): Boolean = songId in likedSongIds

    fun isAlbumSaved(albumId: String): Boolean = savedAlbums.any { it.id == albumId }

    fun isArtistFollowed(artistId: String): Boolean = followedArtists.any { it.id == artistId }

    fun isPlaylistOwned(playlistId: String): Boolean =
        likedPlaylist?.id == playlistId || createdPlaylists.any { it.id == playlistId }

    fun isPlaylistSubscribed(playlistId: String): Boolean =
        playlistSavedOverrides[playlistId] ?: subscribedPlaylists.any { it.id == playlistId }

    fun isPodcastSubscribed(podcastId: String): Boolean =
        podcastSubscribedOverrides[podcastId] ?: subscribedPodcasts.any { it.id == podcastId }

    fun isPodcastSubscribed(podcast: Podcast): Boolean =
        podcastSubscribedOverrides[podcast.id] ?: (podcast.subscribed || subscribedPodcasts.any { it.id == podcast.id })

    fun customSectionState(sectionId: String): PluginCustomLibrarySectionState =
        customSections[sectionId] ?: PluginCustomLibrarySectionState()

    fun mergePlaylistsPage(
        pageResult: PluginUserPlaylistsPage,
        savedAtEpochMs: Long? = null,
    ): PluginLibraryState {
        val nextLiked = if (pageResult.page <= 1) {
            pageResult.likedPlaylist
        } else {
            likedPlaylist ?: pageResult.likedPlaylist
        }
        val likedId = nextLiked?.id
        val rawCreated = if (pageResult.page <= 1) {
            pageResult.created
        } else {
            createdPlaylists + pageResult.created
        }
        val nextCreated = rawCreated
            .asSequence()
            .filter { it.id != likedId }
            .distinctBy { it.id }
            .toImmutableList()
        val createdIds = nextCreated.mapTo(HashSet(nextCreated.size)) { it.id }

        val rawSubscribed = if (pageResult.page <= 1) {
            pageResult.subscribed
        } else {
            subscribedPlaylists + pageResult.subscribed
        }
        val nextSubscribed = rawSubscribed
            .asSequence()
            .filter { it.id != likedId && it.id !in createdIds }
            .distinctBy { it.id }
            .toImmutableList()

        val addedCount = (nextCreated.size - createdPlaylists.size) + (nextSubscribed.size - subscribedPlaylists.size)
        return copy(
            likedPlaylist = nextLiked,
            createdPlaylists = nextCreated,
            subscribedPlaylists = nextSubscribed,
            playlistsPage = pageResult.page,
            playlistsEnd = pageResult.isEnd ||
                (pageResult.page > 1 && pageResult.created.isEmpty() && pageResult.subscribed.isEmpty()) ||
                (pageResult.page > 1 && addedCount <= 0),
            isLoadingPlaylists = false,
            playlistsSavedAtMs = savedAtEpochMs ?: playlistsSavedAtMs,
            playlistsError = null,
            playlistsRemediation = null,
        )
    }

    fun mergeSavedAlbumsPage(
        pageResult: PluginCatalogPage<Album>,
        savedAtEpochMs: Long? = null,
    ): PluginLibraryState {
        val incoming = pageResult.items.map { if (it.isStarred) it else it.copy(isStarred = true) }
        val nextSlice = savedAlbumsSlice.mergePage(
            pageNumber = pageResult.page,
            incoming = incoming,
            incomingIsEnd = pageResult.isEnd,
            keySelector = Album::id,
            savedAtEpochMs = savedAtEpochMs,
        )
        return copy(
            savedAlbums = nextSlice.items,
            albumsPage = nextSlice.page,
            albumsEnd = nextSlice.isEnd,
            isLoadingAlbums = false,
            savedAlbumsSavedAtMs = nextSlice.savedAtMs,
            savedAlbumsError = null,
            savedAlbumsRemediation = null,
        )
    }

    fun mergeFollowedArtistsPage(
        pageResult: PluginCatalogPage<Artist>,
        savedAtEpochMs: Long? = null,
    ): PluginLibraryState {
        val incoming = pageResult.items.map { if (it.isStarred) it else it.copy(isStarred = true) }
        val nextSlice = followedArtistsSlice.mergePage(
            pageNumber = pageResult.page,
            incoming = incoming,
            incomingIsEnd = pageResult.isEnd,
            keySelector = Artist::id,
            savedAtEpochMs = savedAtEpochMs,
        )
        val (sorted, letterMap) = buildSortedArtistsAndIndex(nextSlice.items)
        return copy(
            followedArtists = nextSlice.items,
            sortedFollowedArtists = sorted,
            followedArtistLetterMap = letterMap,
            artistsPage = nextSlice.page,
            artistsEnd = nextSlice.isEnd,
            isLoadingArtists = false,
            followedArtistsSavedAtMs = nextSlice.savedAtMs,
            followedArtistsError = null,
            followedArtistsRemediation = null,
        )
    }

    fun mergeLikedSongsPage(
        pageResult: PluginCatalogPage<Song>,
        savedAtEpochMs: Long? = null,
    ): PluginLibraryState {
        val incoming = pageResult.items.map { if (it.isStarred) it else it.copy(isStarred = true) }
        val nextSlice = likedSongsSlice.mergePage(
            pageNumber = pageResult.page,
            incoming = incoming,
            incomingIsEnd = pageResult.isEnd,
            keySelector = Song::id,
            savedAtEpochMs = savedAtEpochMs,
        )
        val nextIds = (likedSongIds + incoming.map { it.id }).toImmutableSet()
        return copy(
            likedSongs = nextSlice.items,
            likedSongIds = nextIds,
            likedSongsPage = nextSlice.page,
            likedSongsEnd = nextSlice.isEnd,
            isLoadingLikedSongs = false,
            likedSongsSavedAtMs = nextSlice.savedAtMs,
            likedSongsError = null,
            likedSongsRemediation = null,
        )
    }

    fun mergeSubscribedPodcastsPage(
        pageResult: PluginCatalogPage<Podcast>,
        savedAtEpochMs: Long? = null,
    ): PluginLibraryState {
        val incoming = pageResult.items.map { podcast ->
            if (podcast.serverId == null && serverId != null) {
                podcast.copy(serverId = serverId, subscribed = true)
            } else if (!podcast.subscribed) {
                podcast.copy(subscribed = true)
            } else {
                podcast
            }
        }
        val nextSlice = subscribedPodcastsSlice.mergePage(
            pageNumber = pageResult.page,
            incoming = incoming,
            incomingIsEnd = pageResult.isEnd,
            keySelector = Podcast::id,
            savedAtEpochMs = savedAtEpochMs,
        )
        return copy(
            subscribedPodcasts = nextSlice.items,
            subscribedPodcastsPage = nextSlice.page,
            subscribedPodcastsEnd = nextSlice.isEnd,
            isLoadingSubscribedPodcasts = false,
            subscribedPodcastsSavedAtMs = nextSlice.savedAtMs,
            subscribedPodcastsError = null,
            subscribedPodcastsRemediation = null,
        )
    }

    fun mergeRecommendPodcastsPage(
        pageResult: PluginCatalogPage<Podcast>,
    ): PluginLibraryState {
        val incoming = pageResult.items.map { podcast ->
            if (podcast.serverId == null && serverId != null) podcast.copy(serverId = serverId) else podcast
        }
        val nextSlice = recommendPodcastsSlice.mergePage(
            pageNumber = pageResult.page,
            incoming = incoming,
            incomingIsEnd = pageResult.isEnd,
            keySelector = Podcast::id,
        )
        return copy(
            recommendPodcasts = nextSlice.items,
            recommendPodcastsPage = nextSlice.page,
            recommendPodcastsEnd = nextSlice.isEnd,
            isLoadingRecommendPodcasts = false,
            recommendPodcastsError = null,
            recommendPodcastsRemediation = null,
        )
    }

    fun withPodcastSubscribedOptimistic(podcast: Podcast, subscribed: Boolean): PluginLibraryState {
        val normalized = podcast.copy(
            serverId = podcast.serverId ?: serverId,
            subscribed = subscribed,
        )
        val nextSubscribed = if (subscribed) {
            if (subscribedPodcasts.any { it.id == normalized.id }) {
                subscribedPodcasts.map { if (it.id == normalized.id) normalized else it }.toImmutableList()
            } else {
                (listOf(normalized) + subscribedPodcasts).toImmutableList()
            }
        } else {
            subscribedPodcasts.filterNot { it.id == normalized.id }.toImmutableList()
        }
        val nextOverrides = (podcastSubscribedOverrides + (normalized.id to subscribed)).toImmutableMap()
        return copy(
            subscribedPodcasts = nextSubscribed,
            podcastSubscribedOverrides = nextOverrides,
        )
    }

    fun withPodcastSubscribedOverride(podcastId: String, subscribed: Boolean): PluginLibraryState = copy(
        podcastSubscribedOverrides = (podcastSubscribedOverrides + (podcastId to subscribed)).toImmutableMap(),
    )

    fun withEpisodeResumeUpdated(progress: EpisodeResumeProgress): PluginLibraryState = copy(
        episodeResumeMap = (episodeResumeMap + (progress.episodeId to progress)).toImmutableMap(),
    )

    fun withEpisodeResumeMapMerged(persisted: Map<String, EpisodeResumeProgress>): PluginLibraryState {
        if (persisted.isEmpty()) return this
        val merged = LinkedHashMap<String, EpisodeResumeProgress>(persisted.size + episodeResumeMap.size)
        merged.putAll(persisted)
        for ((id, live) in episodeResumeMap) {
            val prev = merged[id]
            if (prev == null || live.updatedAtMs >= prev.updatedAtMs) {
                merged[id] = live
            }
        }
        return copy(episodeResumeMap = merged.toImmutableMap())
    }

    fun withCustomSectionLoading(sectionId: String, loading: Boolean): PluginLibraryState {
        val current = customSections[sectionId] ?: PluginCustomLibrarySectionState()
        val updated = current.copy(
            isLoading = loading,
            errorMessage = if (loading) null else current.errorMessage,
            errorRemediation = if (loading) null else current.errorRemediation,
        )
        return copy(customSections = (customSections + (sectionId to updated)).toImmutableMap())
    }

    fun mergeCustomSectionPage(
        section: PluginLibrarySectionSpec,
        pageResult: PluginCustomSectionPage,
    ): PluginLibraryState {
        val current = customSections[section.id] ?: PluginCustomLibrarySectionState()
        val updated = current.merge(section.itemType, pageResult)
        return copy(customSections = (customSections + (section.id to updated)).toImmutableMap())
    }

    fun withCustomSectionError(
        sectionId: String,
        message: String,
        remediation: PluginErrorRemediation?,
    ): PluginLibraryState {
        val current = customSections[sectionId] ?: PluginCustomLibrarySectionState()
        val updated = current.copy(
            isLoading = false,
            errorMessage = message,
            errorRemediation = remediation,
        )
        return copy(customSections = (customSections + (sectionId to updated)).toImmutableMap())
    }

    fun withSongLikedOptimistic(song: Song, liked: Boolean): PluginLibraryState {
        val nextIds = if (liked) {
            (likedSongIds + song.id).toImmutableSet()
        } else {
            (likedSongIds - song.id).toImmutableSet()
        }
        val nextSongs = if (liked) {
            val starredSong = song.copy(isStarred = true)
            if (likedSongs.any { it.id == song.id }) {
                likedSongs.map { if (it.id == song.id) starredSong else it }.toImmutableList()
            } else if (likedSongsPage > 0) {
                (listOf(starredSong) + likedSongs).toImmutableList()
            } else {
                likedSongs
            }
        } else {
            likedSongs.filterNot { it.id == song.id }.toImmutableList()
        }
        return copy(
            likedSongIds = nextIds,
            likedSongs = nextSongs,
        )
    }

    fun withAlbumSavedOptimistic(album: Album, saved: Boolean): PluginLibraryState {
        val nextAlbums = if (saved) {
            val starred = album.copy(isStarred = true)
            if (savedAlbums.any { it.id == album.id }) {
                savedAlbums.map { if (it.id == album.id) starred else it }.toImmutableList()
            } else {
                (listOf(starred) + savedAlbums).toImmutableList()
            }
        } else {
            savedAlbums.filterNot { it.id == album.id }.toImmutableList()
        }
        return copy(savedAlbums = nextAlbums)
    }

    fun withArtistFollowedOptimistic(artist: Artist, saved: Boolean): PluginLibraryState {
        val nextArtists = if (saved) {
            val starred = artist.copy(isStarred = true)
            if (followedArtists.any { it.id == artist.id }) {
                followedArtists.map { if (it.id == artist.id) starred else it }.toImmutableList()
            } else {
                (listOf(starred) + followedArtists).toImmutableList()
            }
        } else {
            followedArtists.filterNot { it.id == artist.id }.toImmutableList()
        }
        val (sorted, letterMap) = buildSortedArtistsAndIndex(nextArtists)
        return copy(
            followedArtists = nextArtists,
            sortedFollowedArtists = sorted,
            followedArtistLetterMap = letterMap,
        )
    }

    fun withPlaylistSubscribedOptimistic(playlist: Playlist, saved: Boolean): PluginLibraryState {
        val nextSubscribed = if (saved) {
            if (subscribedPlaylists.any { it.id == playlist.id }) {
                subscribedPlaylists
            } else {
                (listOf(playlist) + subscribedPlaylists).toImmutableList()
            }
        } else {
            subscribedPlaylists.filterNot { it.id == playlist.id }.toImmutableList()
        }
        val nextOverrides = (playlistSavedOverrides + (playlist.id to saved)).toImmutableMap()
        return copy(
            subscribedPlaylists = nextSubscribed,
            playlistSavedOverrides = nextOverrides,
        )
    }

    fun withPlaylistSavedOverride(playlistId: String, saved: Boolean): PluginLibraryState = copy(
        playlistSavedOverrides = (playlistSavedOverrides + (playlistId to saved)).toImmutableMap(),
    )

    fun withCreatedPlaylistAdded(playlist: Playlist): PluginLibraryState {
        val editable = playlist.copy(isReadOnly = !capabilities.supportsPlaylistEditTracks)
        val nextCreated = (listOf(editable) + createdPlaylists.filterNot { it.id == editable.id })
            .toImmutableList()
        return copy(createdPlaylists = nextCreated)
    }

    fun withCreatedPlaylistRemoved(playlistId: String): PluginLibraryState = copy(
        createdPlaylists = createdPlaylists.filterNot { it.id == playlistId }.toImmutableList(),
    )

    fun withCreatedPlaylistRenamed(playlistId: String, newTitle: String): PluginLibraryState {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return this
        val updatedCreated = createdPlaylists.map { pl ->
            if (pl.id == playlistId) pl.copy(name = trimmed) else pl
        }.toImmutableList()
        val updatedRecent = recentlyPlayedItems.map { item ->
            if (item is HomeShelfItem.Playlist && item.playlist.id == playlistId) {
                item.copy(playlist = item.playlist.copy(name = trimmed))
            } else {
                item
            }
        }.toImmutableList()
        return copy(
            createdPlaylists = updatedCreated,
            recentlyPlayedItems = updatedRecent,
        )
    }

    /**
     * Looks up the currently cached `songCount` for [playlistId] within [targetServerId] across all
     * in-memory plugin playlist slices, or `null` when absent or scoped to another server.
     */
    fun knownPlaylistSongCount(targetServerId: ServerId, playlistId: String): Int? {
        if (serverId != targetServerId || playlistId.isBlank()) return null
        likedPlaylist?.takeIf { it.id == playlistId && it.serverId == targetServerId }?.let { return it.songCount }
        createdPlaylists.firstOrNull { it.id == playlistId && it.serverId == targetServerId }?.let { return it.songCount }
        subscribedPlaylists.firstOrNull { it.id == playlistId && it.serverId == targetServerId }?.let { return it.songCount }
        customSections.values.forEach { section ->
            section.playlists.firstOrNull { it.id == playlistId && it.serverId == targetServerId }?.let { return it.songCount }
        }
        recentlyPlayedItems.forEach { item ->
            if (item is HomeShelfItem.Playlist &&
                item.playlist.id == playlistId &&
                item.playlist.serverId == targetServerId
            ) {
                return item.playlist.songCount
            }
        }
        return null
    }

    /**
     * Synchronizes a playlist's resolved [songCount] back into in-memory library slices strictly
     * scoped to [targetServerId] (and optional [expectedAuthRevision]) while preserving all other
     * playlist fields.
     *
     * When [isComplete] is `true`, [resolvedSongCount] is treated as the authoritative total.
     * When [isComplete] is `false`, existing known totals are preserved monotonically so partial
     * or failed pagination never shrinks a known total down to the partially loaded count.
     */
    fun withPlaylistSongCountSynced(
        targetServerId: ServerId,
        playlistId: String,
        resolvedSongCount: Int,
        isComplete: Boolean,
        expectedAuthRevision: Long? = null,
    ): PluginLibraryState {
        if (serverId != targetServerId || playlistId.isBlank() || resolvedSongCount < 0) return this
        if (expectedAuthRevision != null && authRevision != expectedAuthRevision) return this

        fun syncPlaylist(playlist: Playlist): Playlist {
            if (playlist.id != playlistId || playlist.serverId != targetServerId) return playlist
            val nextCount = if (isComplete) {
                resolvedSongCount
            } else {
                maxOf(playlist.songCount, resolvedSongCount)
            }
            return if (nextCount == playlist.songCount) playlist else playlist.copy(songCount = nextCount)
        }

        var changed = false
        val nextLiked = likedPlaylist?.let { existing ->
            val updated = syncPlaylist(existing)
            if (updated !== existing) changed = true
            updated
        }

        var createdChanged = false
        val nextCreated = if (createdPlaylists.any { it.id == playlistId && it.serverId == targetServerId }) {
            createdPlaylists.map { pl ->
                val updated = syncPlaylist(pl)
                if (updated !== pl) createdChanged = true
                updated
            }.toImmutableList()
        } else {
            createdPlaylists
        }
        if (createdChanged) changed = true

        var subscribedChanged = false
        val nextSubscribed = if (subscribedPlaylists.any { it.id == playlistId && it.serverId == targetServerId }) {
            subscribedPlaylists.map { pl ->
                val updated = syncPlaylist(pl)
                if (updated !== pl) subscribedChanged = true
                updated
            }.toImmutableList()
        } else {
            subscribedPlaylists
        }
        if (subscribedChanged) changed = true

        var recentChanged = false
        val nextRecent = if (
            recentlyPlayedItems.any {
                it is HomeShelfItem.Playlist && it.playlist.id == playlistId && it.playlist.serverId == targetServerId
            }
        ) {
            recentlyPlayedItems.map { item ->
                if (item is HomeShelfItem.Playlist &&
                    item.playlist.id == playlistId &&
                    item.playlist.serverId == targetServerId
                ) {
                    val updatedPlaylist = syncPlaylist(item.playlist)
                    if (updatedPlaylist !== item.playlist) {
                        recentChanged = true
                        item.copy(playlist = updatedPlaylist)
                    } else {
                        item
                    }
                } else {
                    item
                }
            }.toImmutableList()
        } else {
            recentlyPlayedItems
        }
        if (recentChanged) changed = true

        var customChanged = false
        val nextCustomSections = if (
            customSections.values.any { section ->
                section.playlists.any { it.id == playlistId && it.serverId == targetServerId }
            }
        ) {
            customSections.mapValues { (_, section) ->
                var sectionPlaylistsChanged = false
                val updatedPlaylists = section.playlists.map { pl ->
                    val updated = syncPlaylist(pl)
                    if (updated !== pl) sectionPlaylistsChanged = true
                    updated
                }.toImmutableList()
                if (sectionPlaylistsChanged) {
                    customChanged = true
                    section.copy(playlists = updatedPlaylists)
                } else {
                    section
                }
            }.toImmutableMap()
        } else {
            customSections
        }
        if (customChanged) changed = true

        if (!changed) return this
        return copy(
            likedPlaylist = nextLiked,
            createdPlaylists = if (createdChanged) nextCreated else createdPlaylists,
            subscribedPlaylists = if (subscribedChanged) nextSubscribed else subscribedPlaylists,
            recentlyPlayedItems = if (recentChanged) nextRecent else recentlyPlayedItems,
            customSections = if (customChanged) nextCustomSections else customSections,
        )
    }

    companion object {
        const val MAX_RECENTLY_PLAYED_ITEMS: Int = 24
    }
}

/**
 * Resolves the effective `songCount` for a plugin playlist from detail/pagination metadata.
 *
 * - When [isPaginationComplete] is `true`, the full merged [loadedCount] is authoritative (unless
 *   an empty page arrived unexpectedly while [reportedCount] indicates tracks exist).
 * - When [isPaginationComplete] is `false`, preserves the highest known total across
 *   [existingCount], [reportedCount], and [loadedCount] so partial pagination never shrinks it.
 */
internal fun resolveSyncedPluginPlaylistSongCount(
    existingCount: Int,
    reportedCount: Int,
    loadedCount: Int,
    isPaginationComplete: Boolean,
): Int {
    val safeExisting = existingCount.coerceAtLeast(0)
    val safeReported = reportedCount.coerceAtLeast(0)
    val safeLoaded = loadedCount.coerceAtLeast(0)
    return if (isPaginationComplete) {
        if (safeLoaded > 0 || safeReported == 0) {
            safeLoaded
        } else {
            maxOf(safeExisting, safeReported)
        }
    } else {
        maxOf(safeExisting, safeReported, safeLoaded)
    }
}

/**
 * Pure helper moving an element from [fromIndex] to [toIndex] inside a playlist track list,
 * returning `null` if either index is out of bounds or unchanged.
 */
internal fun <T> movePlaylistTrack(
    items: List<T>,
    fromIndex: Int,
    toIndex: Int,
): ImmutableList<T>? {
    if (fromIndex == toIndex) return null
    if (fromIndex !in items.indices || toIndex !in items.indices) return null
    val mutable = items.toMutableList()
    val moved = mutable.removeAt(fromIndex)
    mutable.add(toIndex, moved)
    return mutable.toImmutableList()
}

internal fun buildSortedArtistsAndIndex(
    artists: List<Artist>,
): Pair<ImmutableList<Artist>, ImmutableMap<Char, Int>> {
    if (artists.isEmpty()) return persistentListOf<Artist>() to persistentMapOf()
    val sorted = artists.sortedBy { it.name.lowercase() }.toImmutableList()
    val letterMap = buildMap<Char, Int> {
        sorted.forEachIndexed { index, artist ->
            val ch = artist.name.trim().firstOrNull()?.uppercaseChar()
            val letter = if (ch != null && ch in 'A'..'Z') ch else '#'
            if (letter !in this) {
                this[letter] = index
            }
        }
    }.toImmutableMap()
    return sorted to letterMap
}

internal fun isPluginAuthFailure(error: Throwable?): Boolean =
    resolvePluginErrorRemediation(error) == PluginErrorRemediation.SIGN_IN

/**
 * Applies the in-memory [likedSongIds] overlay to a list of plugin songs so red/filled star state
 * stays live across Home, Daily Recommendations, Search, Album Detail, and Playlist Detail with
 * zero Room writes.
 */
internal fun ImmutableList<Song>.withPluginLikedOverlay(
    likedSongIds: Set<String>,
): ImmutableList<Song> {
    if (isEmpty()) return this
    var changed = false
    val mapped = map { song ->
        if (!song.serverId.isPluginId) {
            song
        } else {
            val liked = song.id in likedSongIds
            if (song.isStarred != liked) {
                changed = true
                song.copy(isStarred = liked)
            } else {
                song
            }
        }
    }
    return if (changed) mapped.toImmutableList() else this
}

internal fun HomeShelfItem.withPluginLikedOverlay(likedSongIds: Set<String>): HomeShelfItem =
    when (this) {
        is HomeShelfItem.SongItem -> {
            if (!song.serverId.isPluginId) {
                this
            } else {
                val liked = song.id in likedSongIds
                if (song.isStarred != liked) copy(song = song.copy(isStarred = liked)) else this
            }
        }
        else -> this
    }

internal fun ImmutableList<HomeShelfItem>.withPluginLikedShelfOverlay(
    likedSongIds: Set<String>,
): ImmutableList<HomeShelfItem> {
    if (isEmpty()) return this
    var changed = false
    val mapped = map { item ->
        val updated = item.withPluginLikedOverlay(likedSongIds)
        if (updated !== item) changed = true
        updated
    }
    return if (changed) mapped.toImmutableList() else this
}

internal fun ListenNowSectionsState.withPluginLikedOverlay(
    likedSongIds: Set<String>,
): ListenNowSectionsState {
    val nextHero = heroItems.withPluginLikedShelfOverlay(likedSongIds)
    val nextRecent = recentItems.withPluginLikedShelfOverlay(likedSongIds)
    var sectionsChanged = false
    val nextCustomSections = customSections.map { section: HomeSectionSpec ->
        val nextItems = section.items.withPluginLikedShelfOverlay(likedSongIds)
        if (nextItems !== section.items) {
            sectionsChanged = true
            section.copy(items = nextItems)
        } else {
            section
        }
    }
    return if (nextHero === heroItems && nextRecent === recentItems && !sectionsChanged) {
        this
    } else {
        copy(
            heroItems = nextHero,
            recentItems = nextRecent,
            customSections = if (sectionsChanged) nextCustomSections.toImmutableList() else customSections,
        )
    }
}

internal fun PluginCustomLibrarySectionState.withPluginLikedOverlay(
    likedSongIds: Set<String>,
): PluginCustomLibrarySectionState {
    val nextSongs = songs.withPluginLikedOverlay(likedSongIds)
    return if (nextSongs === songs) this else copy(songs = nextSongs)
}

internal fun PluginCustomSearchTabResultState.withPluginLikedOverlay(
    likedSongIds: Set<String>,
): PluginCustomSearchTabResultState {
    val nextSongs = songs.withPluginLikedOverlay(likedSongIds)
    return if (nextSongs === songs) this else copy(songs = nextSongs)
}

internal fun PluginSearchUiState.withPluginLikedOverlay(
    likedSongIds: Set<String>,
): PluginSearchUiState {
    val nextSongs = songs.withPluginLikedOverlay(likedSongIds)
    val nextEpisodes = podcastEpisodes.withPluginLikedOverlay(likedSongIds)
    var tabsChanged = false
    val nextTabs = if (customTabResults.isEmpty()) {
        customTabResults
    } else {
        buildMap(customTabResults.size) {
            for ((tabId, bucket) in customTabResults) {
                val updated = bucket.withPluginLikedOverlay(likedSongIds)
                if (updated !== bucket) tabsChanged = true
                put(tabId, updated)
            }
        }.toImmutableMap()
    }
    return if (nextSongs === songs && nextEpisodes === podcastEpisodes && !tabsChanged) {
        this
    } else {
        copy(
            songs = nextSongs,
            podcastEpisodes = nextEpisodes,
            customTabResults = if (tabsChanged) nextTabs else customTabResults,
        )
    }
}
