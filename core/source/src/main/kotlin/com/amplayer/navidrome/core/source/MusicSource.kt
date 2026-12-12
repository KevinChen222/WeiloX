package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.flow.StateFlow

/**
 * Session-switch isolation hook wired into `ServerSessionCoordinator.registerIsolationListener`
 * so switching active sources immediately cancels in-flight JS/HTTP work from the previous source.
 */
interface PluginSessionIsolator {
    fun onActiveSourceSwitched(nextServerId: ServerId?)
}

/**
 * Playback state snapshot published by a [DelegatedPlaybackBackend].
 */
data class DelegatedPlaybackSnapshot(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val currentSongId: String? = null,
    val errorMessage: String? = null,
)

/**
 * Narrow, 0-Media3 playback contract reserved for source-owned DRM backends
 * (`PlaybackBackendMode.DELEGATED_DRM`).
 */
interface DelegatedPlaybackBackend {
    val serverId: ServerId
    val state: StateFlow<DelegatedPlaybackSnapshot>

    suspend fun prepareAndPlay(song: Song, startPositionMs: Long = 0L): Result<Unit>
    suspend fun play(): Result<Unit>
    suspend fun pause(): Result<Unit>
    suspend fun seekTo(positionMs: Long): Result<Unit>
    suspend fun stop(): Result<Unit>
    fun release()
}

/**
 * Unified platform-agnostic contract for a dynamically pluggable audio source (`plugin:<id>` or
 * future external backends).
 */
interface MusicSource {
    val serverId: ServerId
    val displayName: String
    val capabilities: SourceCapabilities
    val supportedSearchTypes: ImmutableSet<PluginSearchType>
        get() = persistentSetOf()
    val librarySections: ImmutableList<PluginLibrarySectionSpec>
        get() = persistentListOf()
    val hiddenLibraryCategories: ImmutableList<String>
        get() = persistentListOf()
    val customSearchTabs: ImmutableList<PluginCustomSearchTab>
        get() = persistentListOf()

    suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> =
        Result.success(PluginHomeShelfFeed())

    suspend fun search(
        query: String,
        type: PluginSearchType,
        page: Int = 1,
    ): Result<PluginSearchResult> =
        Result.success(PluginSearchResult(query = query, type = type, page = page, isEnd = true))

    suspend fun getAlbumDetail(
        album: Album,
        page: Int = 1,
    ): Result<PluginAlbumDetail> =
        Result.failure(UnsupportedOperationException("Album detail unsupported by ${serverId.value}"))

    suspend fun getAlbumSongs(
        album: Album,
        page: Int = 1,
    ): Result<PluginCatalogPage<Song>> =
        getAlbumDetail(album = album, page = page).map { detail ->
            PluginCatalogPage(
                items = detail.songs,
                page = detail.page.page,
                isEnd = detail.songsIsEnd,
            )
        }

    suspend fun getPlaylistDetail(
        playlist: Playlist,
        page: Int = 1,
    ): Result<PluginPlaylistDetail> =
        Result.failure(UnsupportedOperationException("Playlist detail unsupported by ${serverId.value}"))

    suspend fun getPlaylistSongs(
        playlist: Playlist,
        page: Int = 1,
    ): Result<PluginCatalogPage<Song>> =
        getPlaylistDetail(playlist = playlist, page = page).map { detail ->
            PluginCatalogPage(
                items = detail.songs,
                page = detail.page.page,
                isEnd = detail.songsIsEnd,
            )
        }

    suspend fun getArtistDetail(
        artist: Artist,
        page: Int = 1,
    ): Result<PluginArtistDetail> =
        Result.failure(UnsupportedOperationException("Artist detail unsupported by ${serverId.value}"))

    suspend fun getArtistWorks(
        artist: Artist,
        type: PluginSearchType = PluginSearchType.SONG,
        page: Int = 1,
    ): Result<PluginSearchResult> =
        Result.failure(UnsupportedOperationException("Artist works unsupported by ${serverId.value}"))

    suspend fun getArtistAlbums(
        artist: Artist,
        page: Int = 1,
    ): Result<PluginCatalogPage<Album>> =
        getArtistWorks(artist = artist, type = PluginSearchType.ALBUM, page = page).map { result ->
            PluginCatalogPage(
                items = result.albums,
                page = result.page,
                isEnd = result.isEnd,
            )
        }

    suspend fun getArtistSongs(
        artist: Artist,
        page: Int = 1,
    ): Result<PluginCatalogPage<Song>> =
        getArtistWorks(artist = artist, type = PluginSearchType.SONG, page = page).map { result ->
            PluginCatalogPage(
                items = result.songs,
                page = result.page,
                isEnd = result.isEnd,
            )
        }

    suspend fun getSearchSuggestions(query: String): Result<ImmutableList<String>> =
        Result.success(persistentListOf())

    suspend fun getRecommendSheetTags(): Result<PluginRecommendTagGroups> =
        Result.success(PluginRecommendTagGroups())

    suspend fun getRecommendSheetsByTag(
        tag: PluginRecommendTag?,
        page: Int = 1,
    ): Result<PluginCatalogPage<Playlist>> =
        Result.success(PluginCatalogPage(items = persistentListOf(), page = page, isEnd = true))

    suspend fun getTopLists(): Result<ImmutableList<PluginTopListGroup>> =
        Result.success(persistentListOf())

    suspend fun getTopListDetail(
        topList: Playlist,
        page: Int = 1,
    ): Result<PluginPlaylistDetail> = getPlaylistDetail(topList, page)

    suspend fun importMusicSheet(urlLike: String): Result<PlaylistWithSongs> =
        Result.failure(UnsupportedOperationException("Import music sheet unsupported by ${serverId.value}"))

    suspend fun importMusicItem(urlLike: String): Result<Song> =
        Result.failure(UnsupportedOperationException("Import music item unsupported by ${serverId.value}"))

    suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH,
        forceRefresh: Boolean = false,
    ): ResolvedStreamMedia?

    suspend fun resolveArtwork(
        coverArtId: String,
        sizePx: Int? = null,
    ): ResolvedArtworkMedia? = null

    suspend fun fetchRawLyrics(song: Song): PluginRawLyrics? = null

    // --- User Account Library (in-memory only, zero Room writes) ---

    suspend fun getUserPlaylists(page: Int = 1): Result<PluginUserPlaylistsPage> =
        Result.failure(UnsupportedOperationException("User playlists unsupported by ${serverId.value}"))

    suspend fun getUserLikedSongs(page: Int = 1): Result<PluginCatalogPage<Song>> =
        Result.failure(UnsupportedOperationException("User liked songs unsupported by ${serverId.value}"))

    suspend fun getUserLikedSongIds(): Result<ImmutableSet<String>> =
        Result.failure(UnsupportedOperationException("User liked song IDs unsupported by ${serverId.value}"))

    suspend fun getUserSavedAlbums(page: Int = 1): Result<PluginCatalogPage<Album>> =
        Result.failure(UnsupportedOperationException("User saved albums unsupported by ${serverId.value}"))

    suspend fun getUserFollowedArtists(page: Int = 1): Result<PluginCatalogPage<Artist>> =
        Result.failure(UnsupportedOperationException("User followed artists unsupported by ${serverId.value}"))

    suspend fun getUserRecentSongs(limit: Int = 100): Result<ImmutableList<Song>> =
        Result.failure(UnsupportedOperationException("User recent songs unsupported by ${serverId.value}"))

    // --- Official Daily Recommendations & Discovery ---

    suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> =
        Result.failure(UnsupportedOperationException("Daily recommended songs unsupported by ${serverId.value}"))

    suspend fun getDailyRecommendPlaylists(): Result<ImmutableList<Playlist>> =
        Result.failure(UnsupportedOperationException("Daily recommended playlists unsupported by ${serverId.value}"))

    suspend fun getPersonalFm(): Result<ImmutableList<Song>> =
        Result.failure(UnsupportedOperationException("Personal FM unsupported by ${serverId.value}"))

    // --- Optional Account Mutations ---

    suspend fun setSongLiked(song: Song, liked: Boolean): Result<Boolean> =
        Result.failure(UnsupportedOperationException("Song like mutation unsupported by ${serverId.value}"))

    suspend fun checkCollectionSaved(type: PluginCollectionType, targetId: String): Result<Boolean> =
        Result.failure(UnsupportedOperationException("Collection saved check unsupported by ${serverId.value}"))

    suspend fun checkCollectionSaved(
        type: PluginCollectionType,
        targetId: String,
        targetPayloadJson: String?,
    ): Result<Boolean> = checkCollectionSaved(type = type, targetId = targetId)

    suspend fun setCollectionSaved(
        type: PluginCollectionType,
        targetId: String,
        saved: Boolean,
    ): Result<Boolean> =
        Result.failure(UnsupportedOperationException("Collection save mutation unsupported by ${serverId.value}"))

    suspend fun setCollectionSaved(
        type: PluginCollectionType,
        targetId: String,
        saved: Boolean,
        targetPayloadJson: String?,
    ): Result<Boolean> = setCollectionSaved(type = type, targetId = targetId, saved = saved)

    // --- Podcasts ---

    suspend fun getPodcastDetail(
        podcast: Podcast,
        page: Int = 1,
        sortOrder: PodcastEpisodeSortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
    ): Result<PluginPodcastDetail> =
        Result.failure(UnsupportedOperationException("Podcast detail unsupported by ${serverId.value}"))

    suspend fun getPodcastEpisodes(
        podcast: Podcast,
        page: Int = 1,
        sortOrder: PodcastEpisodeSortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
    ): Result<PluginPageResult<Song>> =
        Result.failure(UnsupportedOperationException("Podcast episodes unsupported by ${serverId.value}"))

    suspend fun getUserSubscribedPodcasts(
        page: Int = 1,
    ): Result<PluginPageResult<Podcast>> =
        Result.failure(UnsupportedOperationException("User subscribed podcasts unsupported by ${serverId.value}"))

    suspend fun getRecommendPodcasts(
        page: Int = 1,
    ): Result<PluginPageResult<Podcast>> =
        Result.failure(UnsupportedOperationException("Recommended podcasts unsupported by ${serverId.value}"))

    suspend fun checkPodcastSubscribed(podcast: Podcast): Result<Boolean> =
        checkCollectionSaved(
            type = PluginCollectionType.PODCAST,
            targetId = podcast.id,
            targetPayloadJson = podcast.sourcePayloadJson,
        )

    suspend fun setPodcastSubscribed(podcast: Podcast, subscribed: Boolean): Result<Boolean> =
        setCollectionSaved(
            type = PluginCollectionType.PODCAST,
            targetId = podcast.id,
            saved = subscribed,
            targetPayloadJson = podcast.sourcePayloadJson,
        )

    // --- Flexible Declarative Library Sections & Custom Search Tabs ---

    suspend fun getLibrarySections(): Result<ImmutableList<PluginLibrarySectionSpec>> =
        Result.success(librarySections)

    suspend fun getLibrarySectionItems(
        section: PluginLibrarySectionSpec,
        page: Int = 1,
    ): Result<PluginCustomSectionPage> =
        Result.failure(UnsupportedOperationException("Custom library section '${section.id}' unsupported by ${serverId.value}"))

    suspend fun searchCustomTab(
        tab: PluginCustomSearchTab,
        query: String,
        page: Int = 1,
    ): Result<PluginSearchResult> =
        Result.failure(UnsupportedOperationException("Custom search tab '${tab.id}' unsupported by ${serverId.value}"))

    suspend fun createPlaylist(request: PluginPlaylistCreateRequest): Result<Playlist> =
        Result.failure(UnsupportedOperationException("Playlist creation unsupported by ${serverId.value}"))

    suspend fun deletePlaylist(playlist: Playlist): Result<Unit> =
        Result.failure(UnsupportedOperationException("Playlist deletion unsupported by ${serverId.value}"))

    suspend fun addSongsToPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> =
        Result.failure(UnsupportedOperationException("Playlist track addition unsupported by ${serverId.value}"))

    suspend fun removeSongsFromPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> =
        Result.failure(UnsupportedOperationException("Playlist track removal unsupported by ${serverId.value}"))

    suspend fun renamePlaylist(playlist: Playlist, newTitle: String): Result<Playlist> =
        Result.failure(UnsupportedOperationException("Playlist rename unsupported by ${serverId.value}"))

    suspend fun reorderPlaylistTracks(
        playlist: Playlist,
        fromIndex: Int,
        toIndex: Int,
    ): Result<Unit> =
        Result.failure(UnsupportedOperationException("Playlist track reorder unsupported by ${serverId.value}"))

    // --- Optional Quality Candidate Query ---

    suspend fun getAvailableQualities(song: Song): Result<ImmutableList<AudioQualityTier>> =
        Result.success(persistentListOf())

    fun cancelInFlightWork() {}
}

/**
 * Live registry of active pluggable [MusicSource] instances, providing synchronous capability
 * queries for playback/cache/preload paths and delegating browse/search/detail operations by [ServerId].
 */
interface SourceRegistry : PluginSessionIsolator {
    val sources: StateFlow<ImmutableList<MusicSource>>

    fun getSource(serverId: ServerId): MusicSource?

    /**
     * Non-blocking capability lookup safe to call from synchronous playback planning and preload
     * checks. Returns `null` when [serverId] is an unregistered or disabled plugin source.
     */
    fun capabilitiesFor(serverId: ServerId): SourceCapabilities? = when {
        serverId.isLocalFolderId -> SourceCapabilities.LOCAL_FOLDER_DEFAULT
        serverId.isSubsonicServerId -> SourceCapabilities.SUBSONIC_DEFAULT
        else -> getSource(serverId)?.capabilities
    }

    fun delegatedPlaybackBackend(serverId: ServerId): DelegatedPlaybackBackend? = null

    suspend fun loadHomeFeed(serverId: ServerId): Result<PluginHomeShelfFeed> =
        getSource(serverId)?.loadHomeFeed()
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun search(
        serverId: ServerId,
        query: String,
        type: PluginSearchType,
        page: Int = 1,
    ): Result<PluginSearchResult> =
        getSource(serverId)?.search(query = query, type = type, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getAlbumDetail(
        serverId: ServerId,
        album: Album,
        page: Int = 1,
    ): Result<PluginAlbumDetail> =
        getSource(serverId)?.getAlbumDetail(album = album, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getAlbumSongs(
        serverId: ServerId,
        album: Album,
        page: Int = 1,
    ): Result<PluginCatalogPage<Song>> =
        getSource(serverId)?.getAlbumSongs(album = album, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getPlaylistDetail(
        serverId: ServerId,
        playlist: Playlist,
        page: Int = 1,
    ): Result<PluginPlaylistDetail> =
        getSource(serverId)?.getPlaylistDetail(playlist = playlist, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getPlaylistSongs(
        serverId: ServerId,
        playlist: Playlist,
        page: Int = 1,
    ): Result<PluginCatalogPage<Song>> =
        getSource(serverId)?.getPlaylistSongs(playlist = playlist, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getArtistDetail(
        serverId: ServerId,
        artist: Artist,
        page: Int = 1,
    ): Result<PluginArtistDetail> =
        getSource(serverId)?.getArtistDetail(artist = artist, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getArtistAlbums(
        serverId: ServerId,
        artist: Artist,
        page: Int = 1,
    ): Result<PluginCatalogPage<Album>> =
        getSource(serverId)?.getArtistAlbums(artist = artist, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getArtistSongs(
        serverId: ServerId,
        artist: Artist,
        page: Int = 1,
    ): Result<PluginCatalogPage<Song>> =
        getSource(serverId)?.getArtistSongs(artist = artist, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getSearchSuggestions(
        serverId: ServerId,
        query: String,
    ): Result<ImmutableList<String>> =
        getSource(serverId)?.getSearchSuggestions(query = query)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getUserPlaylists(
        serverId: ServerId,
        page: Int = 1,
    ): Result<PluginUserPlaylistsPage> =
        getSource(serverId)?.getUserPlaylists(page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getUserLikedSongs(
        serverId: ServerId,
        page: Int = 1,
    ): Result<PluginCatalogPage<Song>> =
        getSource(serverId)?.getUserLikedSongs(page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getUserLikedSongIds(
        serverId: ServerId,
    ): Result<ImmutableSet<String>> =
        getSource(serverId)?.getUserLikedSongIds()
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getUserSavedAlbums(
        serverId: ServerId,
        page: Int = 1,
    ): Result<PluginCatalogPage<Album>> =
        getSource(serverId)?.getUserSavedAlbums(page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getUserFollowedArtists(
        serverId: ServerId,
        page: Int = 1,
    ): Result<PluginCatalogPage<Artist>> =
        getSource(serverId)?.getUserFollowedArtists(page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getUserRecentSongs(
        serverId: ServerId,
        limit: Int = 100,
    ): Result<ImmutableList<Song>> =
        getSource(serverId)?.getUserRecentSongs(limit = limit)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getDailyRecommendSongs(
        serverId: ServerId,
    ): Result<PluginDailyRecommendSongs> =
        getSource(serverId)?.getDailyRecommendSongs()
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getDailyRecommendPlaylists(
        serverId: ServerId,
    ): Result<ImmutableList<Playlist>> =
        getSource(serverId)?.getDailyRecommendPlaylists()
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getPersonalFm(
        serverId: ServerId,
    ): Result<ImmutableList<Song>> =
        getSource(serverId)?.getPersonalFm()
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun setSongLiked(
        serverId: ServerId,
        song: Song,
        liked: Boolean,
    ): Result<Boolean> =
        getSource(serverId)?.setSongLiked(song = song, liked = liked)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun checkCollectionSaved(
        serverId: ServerId,
        type: PluginCollectionType,
        targetId: String,
    ): Result<Boolean> =
        getSource(serverId)?.checkCollectionSaved(type = type, targetId = targetId)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun checkCollectionSaved(
        serverId: ServerId,
        type: PluginCollectionType,
        targetId: String,
        targetPayloadJson: String?,
    ): Result<Boolean> =
        getSource(serverId)?.checkCollectionSaved(
            type = type,
            targetId = targetId,
            targetPayloadJson = targetPayloadJson,
        ) ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun setCollectionSaved(
        serverId: ServerId,
        type: PluginCollectionType,
        targetId: String,
        saved: Boolean,
    ): Result<Boolean> =
        getSource(serverId)?.setCollectionSaved(type = type, targetId = targetId, saved = saved)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun setCollectionSaved(
        serverId: ServerId,
        type: PluginCollectionType,
        targetId: String,
        saved: Boolean,
        targetPayloadJson: String?,
    ): Result<Boolean> =
        getSource(serverId)?.setCollectionSaved(
            type = type,
            targetId = targetId,
            saved = saved,
            targetPayloadJson = targetPayloadJson,
        ) ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getPodcastDetail(
        serverId: ServerId,
        podcast: Podcast,
        page: Int = 1,
        sortOrder: PodcastEpisodeSortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
    ): Result<PluginPodcastDetail> =
        getSource(serverId)?.getPodcastDetail(podcast = podcast, page = page, sortOrder = sortOrder)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getPodcastEpisodes(
        serverId: ServerId,
        podcast: Podcast,
        page: Int = 1,
        sortOrder: PodcastEpisodeSortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
    ): Result<PluginPageResult<Song>> =
        getSource(serverId)?.getPodcastEpisodes(podcast = podcast, page = page, sortOrder = sortOrder)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getUserSubscribedPodcasts(
        serverId: ServerId,
        page: Int = 1,
    ): Result<PluginPageResult<Podcast>> =
        getSource(serverId)?.getUserSubscribedPodcasts(page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getRecommendPodcasts(
        serverId: ServerId,
        page: Int = 1,
    ): Result<PluginPageResult<Podcast>> =
        getSource(serverId)?.getRecommendPodcasts(page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun checkPodcastSubscribed(
        serverId: ServerId,
        podcast: Podcast,
    ): Result<Boolean> =
        getSource(serverId)?.checkPodcastSubscribed(podcast = podcast)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun setPodcastSubscribed(
        serverId: ServerId,
        podcast: Podcast,
        subscribed: Boolean,
    ): Result<Boolean> =
        getSource(serverId)?.setPodcastSubscribed(podcast = podcast, subscribed = subscribed)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getLibrarySections(
        serverId: ServerId,
    ): Result<ImmutableList<PluginLibrarySectionSpec>> =
        getSource(serverId)?.getLibrarySections()
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getLibrarySectionItems(
        serverId: ServerId,
        section: PluginLibrarySectionSpec,
        page: Int = 1,
    ): Result<PluginCustomSectionPage> =
        getSource(serverId)?.getLibrarySectionItems(section = section, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun searchCustomTab(
        serverId: ServerId,
        tab: PluginCustomSearchTab,
        query: String,
        page: Int = 1,
    ): Result<PluginSearchResult> =
        getSource(serverId)?.searchCustomTab(tab = tab, query = query, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun createPlaylist(
        serverId: ServerId,
        request: PluginPlaylistCreateRequest,
    ): Result<Playlist> =
        getSource(serverId)?.createPlaylist(request = request)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun deletePlaylist(
        serverId: ServerId,
        playlist: Playlist,
    ): Result<Unit> =
        getSource(serverId)?.deletePlaylist(playlist = playlist)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun addSongsToPlaylist(
        serverId: ServerId,
        playlist: Playlist,
        songs: List<Song>,
    ): Result<Unit> =
        getSource(serverId)?.addSongsToPlaylist(playlist = playlist, songs = songs)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun removeSongsFromPlaylist(
        serverId: ServerId,
        playlist: Playlist,
        songs: List<Song>,
    ): Result<Unit> =
        getSource(serverId)?.removeSongsFromPlaylist(playlist = playlist, songs = songs)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun renamePlaylist(
        serverId: ServerId,
        playlist: Playlist,
        newTitle: String,
    ): Result<Playlist> =
        getSource(serverId)?.renamePlaylist(playlist = playlist, newTitle = newTitle)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun reorderPlaylistTracks(
        serverId: ServerId,
        playlist: Playlist,
        fromIndex: Int,
        toIndex: Int,
    ): Result<Unit> =
        getSource(serverId)?.reorderPlaylistTracks(
            playlist = playlist,
            fromIndex = fromIndex,
            toIndex = toIndex,
        ) ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getAvailableQualities(
        serverId: ServerId,
        song: Song,
    ): Result<ImmutableList<AudioQualityTier>> =
        getSource(serverId)?.getAvailableQualities(song = song)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))
}
