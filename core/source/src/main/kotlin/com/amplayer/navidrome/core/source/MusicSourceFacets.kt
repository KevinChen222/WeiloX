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

/**
 * Shared identity and capability descriptor inherited by all pluggable music-source facets.
 */
interface MusicSourceIdentity {
    val serverId: ServerId
    val displayName: String
    val capabilities: SourceCapabilities
    val requestPolicy: PluginRequestPolicy
        get() = PluginRequestPolicy.DEFAULT
}

/**
 * Public catalog discovery, search, entity detail, charts, and share-link import facet.
 */
interface MusicCatalogSource : MusicSourceIdentity {
    val supportedSearchTypes: ImmutableSet<PluginSearchType>
        get() = persistentSetOf()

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
            PluginCatalogPage(items = detail.songs, page = detail.page.page, isEnd = detail.songsIsEnd)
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
            PluginCatalogPage(items = detail.songs, page = detail.page.page, isEnd = detail.songsIsEnd)
        }

    suspend fun getArtistDetail(
        artist: Artist,
        page: Int = 1,
    ): Result<PluginArtistDetail> =
        Result.failure(UnsupportedOperationException("Artist detail unsupported by ${serverId.value}"))

    suspend fun getArtistInfo(artist: Artist): Result<PluginArtistInfo?> =
        Result.success(null)

    suspend fun getArtistSections(artist: Artist): Result<PluginArtistSectionsResult?> =
        Result.success(null)

    suspend fun getArtistSectionItems(
        artist: Artist,
        sectionId: String,
        itemType: PluginItemType = PluginItemType.SONG,
        page: Int = 1,
        cursor: String? = null,
    ): Result<PluginArtistSectionPage> = Result.success(
        PluginArtistSectionPage(
            sectionId = sectionId,
            itemType = itemType,
            items = persistentListOf(),
            page = if (cursor == null) page.coerceAtLeast(1) else null,
            isEnd = true,
        ),
    )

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
            PluginCatalogPage(items = result.albums, page = result.page, isEnd = result.isEnd)
        }

    suspend fun getArtistSongs(
        artist: Artist,
        page: Int = 1,
    ): Result<PluginCatalogPage<Song>> =
        getArtistWorks(artist = artist, type = PluginSearchType.SONG, page = page).map { result ->
            PluginCatalogPage(items = result.songs, page = result.page, isEnd = result.isEnd)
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

    suspend fun getShareLink(
        targetType: PluginShareTargetType,
        targetId: String,
        targetPayloadJson: String? = null,
    ): Result<PluginShareLinkResult?> = Result.success(null)

    suspend fun getShareLink(
        targetType: PluginShareTargetType,
        targetId: String,
        targetPayloadJson: String? = null,
        options: PluginShareCreateOptions?,
    ): Result<PluginShareLinkResult?> = getShareLink(
        targetType = targetType,
        targetId = targetId,
        targetPayloadJson = targetPayloadJson,
    )

    suspend fun getPlaybackContinuation(
        song: Song,
        context: PluginPlaybackContinuationContext = PluginPlaybackContinuationContext(),
    ): Result<PluginPlaybackContinuationResult> =
        Result.failure(UnsupportedOperationException("getPlaybackContinuation is not supported by ${serverId.value}"))
}

/**
 * Ephemeral stream URL, artwork, raw lyrics, quality catalog, and cancellation facet.
 */
interface MusicMediaResolveSource : MusicSourceIdentity {
    suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH,
        forceRefresh: Boolean = false,
    ): ResolvedStreamMedia?

    suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH,
        hints: StreamResolutionHints,
    ): ResolvedStreamMedia? = resolveStream(
        song = song,
        qualityTier = qualityTier,
        forceRefresh = hints.forceRefresh,
    )

    suspend fun resolveArtwork(
        coverArtId: String,
        sizePx: Int? = null,
    ): ResolvedArtworkMedia? = null

    suspend fun fetchRawLyrics(song: Song): PluginRawLyrics? = null

    suspend fun getAvailableQualities(song: Song): Result<ImmutableList<AudioQualityTier>> =
        Result.success(persistentListOf())

    fun cancelInFlightWork() {}
}

/**
 * Signed-in account library reads, personalized recommendations, and like/save mutations facet.
 */
interface MusicAccountLibrarySource : MusicSourceIdentity {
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

    suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> =
        Result.failure(UnsupportedOperationException("Daily recommended songs unsupported by ${serverId.value}"))

    suspend fun getDailyRecommendPlaylists(): Result<ImmutableList<Playlist>> =
        Result.failure(UnsupportedOperationException("Daily recommended playlists unsupported by ${serverId.value}"))

    suspend fun getPersonalFm(): Result<ImmutableList<Song>> =
        Result.failure(UnsupportedOperationException("Personal FM unsupported by ${serverId.value}"))

    suspend fun setSongLiked(song: Song, liked: Boolean): Result<Boolean> =
        Result.failure(UnsupportedOperationException("Song like mutation unsupported by ${serverId.value}"))

    suspend fun setSongRating(song: Song, rating: Int): Result<Boolean> =
        Result.failure(UnsupportedOperationException("Song rating mutation unsupported by ${serverId.value}"))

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

    suspend fun getPlayQueue(): Result<PluginRemotePlayQueue?> =
        Result.failure(UnsupportedOperationException("Remote play queue read unsupported by ${serverId.value}"))

    suspend fun savePlayQueue(request: PluginSavePlayQueueRequest): Result<Boolean> =
        Result.failure(UnsupportedOperationException("Remote play queue write unsupported by ${serverId.value}"))
}

/**
 * Online playlist CRUD, track membership, rename, and track-reorder facet.
 */
interface MusicPlaylistWriteSource : MusicSourceIdentity {
    suspend fun createPlaylist(request: PluginPlaylistCreateRequest): Result<Playlist> =
        Result.failure(UnsupportedOperationException("Playlist creation unsupported by ${serverId.value}"))

    suspend fun deletePlaylist(playlist: Playlist): Result<Unit> =
        Result.failure(UnsupportedOperationException("Playlist deletion unsupported by ${serverId.value}"))

    suspend fun addSongsToPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> =
        Result.failure(UnsupportedOperationException("Playlist track addition unsupported by ${serverId.value}"))

    suspend fun removeSongsFromPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> =
        Result.failure(UnsupportedOperationException("Playlist track removal unsupported by ${serverId.value}"))

    suspend fun removeSongsFromPlaylist(
        playlist: Playlist,
        songs: List<Song>,
        songIndexes: List<Int>,
    ): Result<Unit> = removeSongsFromPlaylist(playlist = playlist, songs = songs)

    suspend fun renamePlaylist(playlist: Playlist, newTitle: String): Result<Playlist> =
        Result.failure(UnsupportedOperationException("Playlist rename unsupported by ${serverId.value}"))

    suspend fun updatePlaylistMetadata(
        playlist: Playlist,
        patch: PluginPlaylistMetadataPatch,
    ): Result<Playlist> =
        Result.failure(UnsupportedOperationException("Playlist metadata update unsupported by ${serverId.value}"))

    suspend fun replacePlaylistTracks(
        playlist: Playlist,
        songs: List<Song>,
        request: PluginPlaylistReplaceRequest = PluginPlaylistReplaceRequest(),
    ): Result<PlaylistWithSongs> =
        Result.failure(UnsupportedOperationException("Playlist track replacement unsupported by ${serverId.value}"))

    suspend fun reorderPlaylistTracks(
        playlist: Playlist,
        fromIndex: Int,
        toIndex: Int,
    ): Result<Unit> =
        Result.failure(UnsupportedOperationException("Playlist track reorder unsupported by ${serverId.value}"))
}

/**
 * Podcast / audio-show catalog, episode listing, and subscription facet.
 */
interface MusicPodcastSource : MusicSourceIdentity {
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
        Result.failure(UnsupportedOperationException("Collection saved check unsupported by ${serverId.value}"))

    suspend fun setPodcastSubscribed(podcast: Podcast, subscribed: Boolean): Result<Boolean> =
        Result.failure(UnsupportedOperationException("Collection save mutation unsupported by ${serverId.value}"))
}

/**
 * Declarative custom Library sections and custom Search tabs extension facet.
 */
interface MusicCustomExtensionSource : MusicSourceIdentity {
    val librarySections: ImmutableList<PluginLibrarySectionSpec>
        get() = persistentListOf()

    val hiddenLibraryCategories: ImmutableList<String>
        get() = persistentListOf()

    val customSearchTabs: ImmutableList<PluginCustomSearchTab>
        get() = persistentListOf()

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
}

/**
 * Dynamic cover art URL/candidate resolution facet backed by a plugin's `getCoverArt` hook.
 */
interface MusicCoverArtSource : MusicSourceIdentity {
    suspend fun resolveCoverArtCandidates(
        coverArtId: String,
        sizePx: Int? = null,
    ): Result<List<ResolvedArtworkMedia>> =
        Result.failure(UnsupportedOperationException("getCoverArt is not supported by ${serverId.value}"))
}

/**
 * Play submission / now-playing scrobble facet backed by a plugin's `scrobble` hook.
 */
interface MusicScrobbleSource : MusicSourceIdentity {
    val scrobblePolicy: PluginScrobblePolicy
        get() = PluginScrobblePolicy.DEFAULT

    suspend fun scrobble(request: PluginScrobbleRequest): Result<Boolean> =
        Result.failure(UnsupportedOperationException("scrobble is not supported by ${serverId.value}"))
}

/**
 * Similar-track and random-song radio discovery facet.
 */
interface MusicRadioDiscoverySource : MusicSourceIdentity {
    suspend fun getSimilarSongs(song: Song, count: Int = 20): Result<ImmutableList<Song>> =
        Result.failure(UnsupportedOperationException("getSimilarSongs is not supported by ${serverId.value}"))

    suspend fun getRandomSongs(
        request: PluginRandomSongsRequest = PluginRandomSongsRequest(),
    ): Result<ImmutableList<Song>> =
        Result.failure(UnsupportedOperationException("getRandomSongs is not supported by ${serverId.value}"))
}

/**
 * Remote share listing and revocation facet.
 */
interface MusicShareManagementSource : MusicSourceIdentity {
    suspend fun listShares(): Result<ImmutableList<PluginShareRecord>> =
        Result.failure(UnsupportedOperationException("listShares is not supported by ${serverId.value}"))

    suspend fun deleteShare(shareId: String): Result<Boolean> =
        Result.failure(UnsupportedOperationException("deleteShare is not supported by ${serverId.value}"))
}

/**
 * Optional animated album artwork resolution facet backed by a plugin's `getAnimatedArtwork` hook.
 * Sources without animated artwork support degrade cleanly by returning `Result.success(null)`.
 */
interface AnimatedArtworkFacet : MusicSourceIdentity {
    suspend fun getAnimatedArtwork(album: Album): Result<PluginAnimatedArtworkSpec?> =
        Result.success(null)
}
