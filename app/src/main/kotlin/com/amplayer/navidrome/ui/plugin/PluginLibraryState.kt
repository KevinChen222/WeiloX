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
import com.amplayer.navidrome.ui.HomeShelfItem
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
    val authError: String? = null,
) {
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
            authError = null,
        )
    }

    fun mergeSavedAlbumsPage(
        pageResult: PluginCatalogPage<Album>,
        savedAtEpochMs: Long? = null,
    ): PluginLibraryState {
        val incoming = pageResult.items.map { if (it.isStarred) it else it.copy(isStarred = true) }
        val merged = if (pageResult.page <= 1) {
            incoming.distinctBy { it.id }.toImmutableList()
        } else {
            (savedAlbums + incoming).distinctBy { it.id }.toImmutableList()
        }
        val addedCount = merged.size - savedAlbums.size
        return copy(
            savedAlbums = merged,
            albumsPage = pageResult.page,
            albumsEnd = pageResult.isEnd ||
                (pageResult.page > 1 && (pageResult.items.isEmpty() || addedCount <= 0)),
            isLoadingAlbums = false,
            savedAlbumsSavedAtMs = savedAtEpochMs ?: savedAlbumsSavedAtMs,
            authError = null,
        )
    }

    fun mergeFollowedArtistsPage(
        pageResult: PluginCatalogPage<Artist>,
        savedAtEpochMs: Long? = null,
    ): PluginLibraryState {
        val incoming = pageResult.items.map { if (it.isStarred) it else it.copy(isStarred = true) }
        val merged = if (pageResult.page <= 1) {
            incoming.distinctBy { it.id }.toImmutableList()
        } else {
            (followedArtists + incoming).distinctBy { it.id }.toImmutableList()
        }
        val addedCount = merged.size - followedArtists.size
        val (sorted, letterMap) = buildSortedArtistsAndIndex(merged)
        return copy(
            followedArtists = merged,
            sortedFollowedArtists = sorted,
            followedArtistLetterMap = letterMap,
            artistsPage = pageResult.page,
            artistsEnd = pageResult.isEnd ||
                (pageResult.page > 1 && (pageResult.items.isEmpty() || addedCount <= 0)),
            isLoadingArtists = false,
            followedArtistsSavedAtMs = savedAtEpochMs ?: followedArtistsSavedAtMs,
            authError = null,
        )
    }

    fun mergeLikedSongsPage(
        pageResult: PluginCatalogPage<Song>,
        savedAtEpochMs: Long? = null,
    ): PluginLibraryState {
        val incoming = pageResult.items.map { if (it.isStarred) it else it.copy(isStarred = true) }
        val merged = if (pageResult.page <= 1) {
            incoming.distinctBy { it.id }.toImmutableList()
        } else {
            (likedSongs + incoming).distinctBy { it.id }.toImmutableList()
        }
        val addedCount = merged.size - likedSongs.size
        val nextIds = (likedSongIds + incoming.map { it.id }).toImmutableSet()
        return copy(
            likedSongs = merged,
            likedSongIds = nextIds,
            likedSongsPage = pageResult.page,
            likedSongsEnd = pageResult.isEnd ||
                (pageResult.page > 1 && (pageResult.items.isEmpty() || addedCount <= 0)),
            isLoadingLikedSongs = false,
            likedSongsSavedAtMs = savedAtEpochMs ?: likedSongsSavedAtMs,
            authError = null,
        )
    }

    fun mergeSubscribedPodcastsPage(
        pageResult: PluginCatalogPage<Podcast>,
        savedAtEpochMs: Long? = null,
    ): PluginLibraryState {
        val incoming = pageResult.items.map { podcast ->
            val withServer = if (podcast.serverId == null && serverId != null) {
                podcast.copy(serverId = serverId, subscribed = true)
            } else if (!podcast.subscribed) {
                podcast.copy(subscribed = true)
            } else {
                podcast
            }
            withServer
        }
        val merged = if (pageResult.page <= 1) {
            incoming.distinctBy { it.id }.toImmutableList()
        } else {
            (subscribedPodcasts + incoming).distinctBy { it.id }.toImmutableList()
        }
        val addedCount = merged.size - subscribedPodcasts.size
        return copy(
            subscribedPodcasts = merged,
            subscribedPodcastsPage = pageResult.page,
            subscribedPodcastsEnd = pageResult.isEnd ||
                (pageResult.page > 1 && (pageResult.items.isEmpty() || addedCount <= 0)),
            isLoadingSubscribedPodcasts = false,
            subscribedPodcastsSavedAtMs = savedAtEpochMs ?: subscribedPodcastsSavedAtMs,
            authError = null,
        )
    }

    fun mergeRecommendPodcastsPage(
        pageResult: PluginCatalogPage<Podcast>,
    ): PluginLibraryState {
        val incoming = pageResult.items.map { podcast ->
            if (podcast.serverId == null && serverId != null) podcast.copy(serverId = serverId) else podcast
        }
        val merged = if (pageResult.page <= 1) {
            incoming.distinctBy { it.id }.toImmutableList()
        } else {
            (recommendPodcasts + incoming).distinctBy { it.id }.toImmutableList()
        }
        val addedCount = merged.size - recommendPodcasts.size
        return copy(
            recommendPodcasts = merged,
            recommendPodcastsPage = pageResult.page,
            recommendPodcastsEnd = pageResult.isEnd ||
                (pageResult.page > 1 && (pageResult.items.isEmpty() || addedCount <= 0)),
            isLoadingRecommendPodcasts = false,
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

    companion object {
        const val MAX_RECENTLY_PLAYED_ITEMS: Int = 24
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
