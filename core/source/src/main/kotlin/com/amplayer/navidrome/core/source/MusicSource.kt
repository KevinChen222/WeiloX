package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.coroutines.flow.StateFlow

/**
 * Session-switch isolation hook wired into `ServerSessionCoordinator.registerIsolationListener`
 * so switching active sources immediately cancels in-flight JS/HTTP work from the previous source.
 */
interface PluginSessionIsolator {
    fun onActiveSourceSwitched(nextServerId: ServerId?)
}

/**
 * Unified platform-agnostic contract for a dynamically pluggable audio source (`plugin:<id>` or
 * future external backends), composed from cohesive domain facets in [MusicSourceFacets.kt].
 */
interface MusicSource :
    MusicCatalogSource,
    MusicMediaResolveSource,
    MusicAccountLibrarySource,
    MusicPlaylistWriteSource,
    MusicPodcastSource,
    MusicCustomExtensionSource,
    MusicCoverArtSource,
    MusicScrobbleSource,
    MusicRadioDiscoverySource,
    MusicShareManagementSource,
    CatalogSyncFacet,
    AnimatedArtworkFacet {

    override suspend fun checkPodcastSubscribed(podcast: Podcast): Result<Boolean> =
        checkCollectionSaved(
            type = PluginCollectionType.PODCAST,
            targetId = podcast.id,
            targetPayloadJson = podcast.sourcePayloadJson,
        )

    override suspend fun setPodcastSubscribed(podcast: Podcast, subscribed: Boolean): Result<Boolean> =
        setCollectionSaved(
            type = PluginCollectionType.PODCAST,
            targetId = podcast.id,
            saved = subscribed,
            targetPayloadJson = podcast.sourcePayloadJson,
        )
}

/**
 * Live registry of active pluggable [MusicSource] instances, providing synchronous capability and
 * facet lookups plus `ServerId`-routed delegation across all [MusicSource] operations.
 */
interface SourceRegistry : PluginSessionIsolator {
    val sources: StateFlow<ImmutableList<MusicSource>>

    fun getSource(serverId: ServerId): MusicSource?

    /**
     * Resolves a typed domain facet ([MusicCatalogSource], [MusicAccountLibrarySource],
     * [MusicPlaylistWriteSource], [MusicPodcastSource], [MusicCustomExtensionSource],
     * [MusicMediaResolveSource]) for [serverId], or `null` when unavailable.
     */
    fun <T : Any> facet(serverId: ServerId, facetClass: Class<T>): T? {
        val source = getSource(serverId) ?: return null
        return if (facetClass.isInstance(source)) facetClass.cast(source) else null
    }

    /**
     * Non-blocking capability lookup safe to call from synchronous playback planning and preload
     * checks. Returns `null` when [serverId] is an unregistered/disabled plugin source or a
     * legacy native Subsonic ID (native Subsonic runtime has been removed in favor of plugins).
     */
    fun capabilitiesFor(serverId: ServerId): SourceCapabilities? = when {
        serverId.isLocalFolderId -> SourceCapabilities.LOCAL_FOLDER_DEFAULT
        serverId.isSubsonicServerId -> null
        else -> getSource(serverId)?.capabilities
    }

    /** Non-blocking scrobble policy lookup defaulting to legacy threshold semantics when omitted. */
    fun scrobblePolicyFor(serverId: ServerId): PluginScrobblePolicy =
        getSource(serverId)?.scrobblePolicy ?: PluginScrobblePolicy.DEFAULT

    /** Non-blocking request pacing policy lookup for outbound delivery throttling. */
    fun requestPolicyFor(serverId: ServerId): PluginRequestPolicy =
        getSource(serverId)?.requestPolicy ?: PluginRequestPolicy.DEFAULT

    suspend fun loadHomeFeed(serverId: ServerId): Result<PluginHomeShelfFeed> =
        withSource(serverId) { it.loadHomeFeed() }

    suspend fun search(
        serverId: ServerId,
        query: String,
        type: PluginSearchType,
        page: Int = 1,
    ): Result<PluginSearchResult> =
        withSource(serverId) { it.search(query = query, type = type, page = page) }

    suspend fun getAlbumDetail(serverId: ServerId, album: Album, page: Int = 1): Result<PluginAlbumDetail> =
        withSource(serverId) { it.getAlbumDetail(album = album, page = page) }

    suspend fun getAlbumSongs(serverId: ServerId, album: Album, page: Int = 1): Result<PluginCatalogPage<Song>> =
        withSource(serverId) { it.getAlbumSongs(album = album, page = page) }

    suspend fun getPlaylistDetail(serverId: ServerId, playlist: Playlist, page: Int = 1): Result<PluginPlaylistDetail> =
        withSource(serverId) { it.getPlaylistDetail(playlist = playlist, page = page) }

    suspend fun getPlaylistSongs(serverId: ServerId, playlist: Playlist, page: Int = 1): Result<PluginCatalogPage<Song>> =
        withSource(serverId) { it.getPlaylistSongs(playlist = playlist, page = page) }

    suspend fun getArtistDetail(serverId: ServerId, artist: Artist, page: Int = 1): Result<PluginArtistDetail> =
        withSource(serverId) { it.getArtistDetail(artist = artist, page = page) }

    suspend fun getArtistInfo(serverId: ServerId, artist: Artist): Result<PluginArtistInfo?> =
        withSource(serverId) { it.getArtistInfo(artist = artist) }

    suspend fun getArtistSections(
        serverId: ServerId,
        artist: Artist,
    ): Result<PluginArtistSectionsResult?> =
        withSource(serverId) { it.getArtistSections(artist = artist) }

    suspend fun getArtistSectionItems(
        serverId: ServerId,
        artist: Artist,
        sectionId: String,
        itemType: PluginItemType = PluginItemType.SONG,
        page: Int = 1,
        cursor: String? = null,
    ): Result<PluginArtistSectionPage> =
        withSource(serverId) {
            it.getArtistSectionItems(
                artist = artist,
                sectionId = sectionId,
                itemType = itemType,
                page = page,
                cursor = cursor,
            )
        }

    suspend fun getArtistWorks(
        serverId: ServerId,
        artist: Artist,
        type: PluginSearchType = PluginSearchType.SONG,
        page: Int = 1,
    ): Result<PluginSearchResult> =
        withSource(serverId) { it.getArtistWorks(artist = artist, type = type, page = page) }

    suspend fun getArtistAlbums(serverId: ServerId, artist: Artist, page: Int = 1): Result<PluginCatalogPage<Album>> =
        withSource(serverId) { it.getArtistAlbums(artist = artist, page = page) }

    suspend fun getArtistSongs(serverId: ServerId, artist: Artist, page: Int = 1): Result<PluginCatalogPage<Song>> =
        withSource(serverId) { it.getArtistSongs(artist = artist, page = page) }

    suspend fun getSearchSuggestions(serverId: ServerId, query: String): Result<ImmutableList<String>> =
        withSource(serverId) { it.getSearchSuggestions(query = query) }

    suspend fun getRecommendSheetTags(serverId: ServerId): Result<PluginRecommendTagGroups> =
        withSource(serverId) { it.getRecommendSheetTags() }

    suspend fun getRecommendSheetsByTag(
        serverId: ServerId,
        tag: PluginRecommendTag?,
        page: Int = 1,
    ): Result<PluginCatalogPage<Playlist>> =
        withSource(serverId) { it.getRecommendSheetsByTag(tag = tag, page = page) }

    suspend fun getTopLists(serverId: ServerId): Result<ImmutableList<PluginTopListGroup>> =
        withSource(serverId) { it.getTopLists() }

    suspend fun getTopListDetail(serverId: ServerId, topList: Playlist, page: Int = 1): Result<PluginPlaylistDetail> =
        withSource(serverId) { it.getTopListDetail(topList = topList, page = page) }

    suspend fun importMusicSheet(serverId: ServerId, urlLike: String): Result<PlaylistWithSongs> =
        withSource(serverId) { it.importMusicSheet(urlLike = urlLike) }

    suspend fun importMusicItem(serverId: ServerId, urlLike: String): Result<Song> =
        withSource(serverId) { it.importMusicItem(urlLike = urlLike) }

    suspend fun getShareLink(
        serverId: ServerId,
        targetType: PluginShareTargetType,
        targetId: String,
        targetPayloadJson: String? = null,
    ): Result<PluginShareLinkResult?> =
        withSource(serverId) {
            it.getShareLink(
                targetType = targetType,
                targetId = targetId,
                targetPayloadJson = targetPayloadJson,
            )
        }

    suspend fun getShareLink(
        serverId: ServerId,
        targetType: PluginShareTargetType,
        targetId: String,
        targetPayloadJson: String? = null,
        options: PluginShareCreateOptions?,
    ): Result<PluginShareLinkResult?> =
        withSource(serverId) {
            it.getShareLink(
                targetType = targetType,
                targetId = targetId,
                targetPayloadJson = targetPayloadJson,
                options = options,
            )
        }

    suspend fun getUserPlaylists(serverId: ServerId, page: Int = 1): Result<PluginUserPlaylistsPage> =
        withSource(serverId) { it.getUserPlaylists(page = page) }

    suspend fun getUserLikedSongs(serverId: ServerId, page: Int = 1): Result<PluginCatalogPage<Song>> =
        withSource(serverId) { it.getUserLikedSongs(page = page) }

    suspend fun getUserLikedSongIds(serverId: ServerId): Result<ImmutableSet<String>> =
        withSource(serverId) { it.getUserLikedSongIds() }

    suspend fun getUserSavedAlbums(serverId: ServerId, page: Int = 1): Result<PluginCatalogPage<Album>> =
        withSource(serverId) { it.getUserSavedAlbums(page = page) }

    suspend fun getUserFollowedArtists(serverId: ServerId, page: Int = 1): Result<PluginCatalogPage<Artist>> =
        withSource(serverId) { it.getUserFollowedArtists(page = page) }

    suspend fun getUserRecentSongs(serverId: ServerId, limit: Int = 100): Result<ImmutableList<Song>> =
        withSource(serverId) { it.getUserRecentSongs(limit = limit) }

    suspend fun getDailyRecommendSongs(serverId: ServerId): Result<PluginDailyRecommendSongs> =
        withSource(serverId) { it.getDailyRecommendSongs() }

    suspend fun getDailyRecommendPlaylists(serverId: ServerId): Result<ImmutableList<Playlist>> =
        withSource(serverId) { it.getDailyRecommendPlaylists() }

    suspend fun getPersonalFm(serverId: ServerId): Result<ImmutableList<Song>> =
        withSource(serverId) { it.getPersonalFm() }

    suspend fun setSongLiked(serverId: ServerId, song: Song, liked: Boolean): Result<Boolean> =
        withSource(serverId) { it.setSongLiked(song = song, liked = liked) }

    suspend fun setSongRating(serverId: ServerId, song: Song, rating: Int): Result<Boolean> =
        withSource(serverId) { it.setSongRating(song = song, rating = rating) }

    suspend fun getPlayQueue(serverId: ServerId): Result<PluginRemotePlayQueue?> =
        withSource(serverId) { it.getPlayQueue() }

    suspend fun savePlayQueue(
        serverId: ServerId,
        request: PluginSavePlayQueueRequest,
    ): Result<Boolean> =
        withSource(serverId) { it.savePlayQueue(request = request) }

    suspend fun checkCollectionSaved(
        serverId: ServerId,
        type: PluginCollectionType,
        targetId: String,
    ): Result<Boolean> =
        withSource(serverId) { it.checkCollectionSaved(type = type, targetId = targetId) }

    suspend fun checkCollectionSaved(
        serverId: ServerId,
        type: PluginCollectionType,
        targetId: String,
        targetPayloadJson: String?,
    ): Result<Boolean> =
        withSource(serverId) {
            it.checkCollectionSaved(type = type, targetId = targetId, targetPayloadJson = targetPayloadJson)
        }

    suspend fun setCollectionSaved(
        serverId: ServerId,
        type: PluginCollectionType,
        targetId: String,
        saved: Boolean,
    ): Result<Boolean> =
        withSource(serverId) { it.setCollectionSaved(type = type, targetId = targetId, saved = saved) }

    suspend fun setCollectionSaved(
        serverId: ServerId,
        type: PluginCollectionType,
        targetId: String,
        saved: Boolean,
        targetPayloadJson: String?,
    ): Result<Boolean> =
        withSource(serverId) {
            it.setCollectionSaved(type = type, targetId = targetId, saved = saved, targetPayloadJson = targetPayloadJson)
        }

    suspend fun getPodcastDetail(
        serverId: ServerId,
        podcast: Podcast,
        page: Int = 1,
        sortOrder: PodcastEpisodeSortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
    ): Result<PluginPodcastDetail> =
        withSource(serverId) { it.getPodcastDetail(podcast = podcast, page = page, sortOrder = sortOrder) }

    suspend fun getPodcastEpisodes(
        serverId: ServerId,
        podcast: Podcast,
        page: Int = 1,
        sortOrder: PodcastEpisodeSortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
    ): Result<PluginPageResult<Song>> =
        withSource(serverId) { it.getPodcastEpisodes(podcast = podcast, page = page, sortOrder = sortOrder) }

    suspend fun getUserSubscribedPodcasts(serverId: ServerId, page: Int = 1): Result<PluginPageResult<Podcast>> =
        withSource(serverId) { it.getUserSubscribedPodcasts(page = page) }

    suspend fun getRecommendPodcasts(serverId: ServerId, page: Int = 1): Result<PluginPageResult<Podcast>> =
        withSource(serverId) { it.getRecommendPodcasts(page = page) }

    suspend fun checkPodcastSubscribed(serverId: ServerId, podcast: Podcast): Result<Boolean> =
        withSource(serverId) { it.checkPodcastSubscribed(podcast = podcast) }

    suspend fun setPodcastSubscribed(serverId: ServerId, podcast: Podcast, subscribed: Boolean): Result<Boolean> =
        withSource(serverId) { it.setPodcastSubscribed(podcast = podcast, subscribed = subscribed) }

    suspend fun getLibrarySections(serverId: ServerId): Result<ImmutableList<PluginLibrarySectionSpec>> =
        withSource(serverId) { it.getLibrarySections() }

    suspend fun getLibrarySectionItems(
        serverId: ServerId,
        section: PluginLibrarySectionSpec,
        page: Int = 1,
    ): Result<PluginCustomSectionPage> =
        withSource(serverId) { it.getLibrarySectionItems(section = section, page = page) }

    suspend fun searchCustomTab(
        serverId: ServerId,
        tab: PluginCustomSearchTab,
        query: String,
        page: Int = 1,
    ): Result<PluginSearchResult> =
        withSource(serverId) { it.searchCustomTab(tab = tab, query = query, page = page) }

    suspend fun createPlaylist(serverId: ServerId, request: PluginPlaylistCreateRequest): Result<Playlist> =
        withSource(serverId) { it.createPlaylist(request = request) }

    suspend fun deletePlaylist(serverId: ServerId, playlist: Playlist): Result<Unit> =
        withSource(serverId) { it.deletePlaylist(playlist = playlist) }

    suspend fun addSongsToPlaylist(serverId: ServerId, playlist: Playlist, songs: List<Song>): Result<Unit> =
        withSource(serverId) { it.addSongsToPlaylist(playlist = playlist, songs = songs) }

    suspend fun removeSongsFromPlaylist(serverId: ServerId, playlist: Playlist, songs: List<Song>): Result<Unit> =
        withSource(serverId) { it.removeSongsFromPlaylist(playlist = playlist, songs = songs) }

    suspend fun removeSongsFromPlaylist(
        serverId: ServerId,
        playlist: Playlist,
        songs: List<Song>,
        songIndexes: List<Int>,
    ): Result<Unit> =
        withSource(serverId) { it.removeSongsFromPlaylist(playlist = playlist, songs = songs, songIndexes = songIndexes) }

    suspend fun renamePlaylist(serverId: ServerId, playlist: Playlist, newTitle: String): Result<Playlist> =
        withSource(serverId) { it.renamePlaylist(playlist = playlist, newTitle = newTitle) }

    suspend fun updatePlaylistMetadata(
        serverId: ServerId,
        playlist: Playlist,
        patch: PluginPlaylistMetadataPatch,
    ): Result<Playlist> =
        withSource(serverId) { it.updatePlaylistMetadata(playlist = playlist, patch = patch) }

    suspend fun replacePlaylistTracks(
        serverId: ServerId,
        playlist: Playlist,
        songs: List<Song>,
        request: PluginPlaylistReplaceRequest = PluginPlaylistReplaceRequest(),
    ): Result<PlaylistWithSongs> =
        withSource(serverId) { it.replacePlaylistTracks(playlist = playlist, songs = songs, request = request) }

    suspend fun reorderPlaylistTracks(
        serverId: ServerId,
        playlist: Playlist,
        fromIndex: Int,
        toIndex: Int,
    ): Result<Unit> =
        withSource(serverId) { it.reorderPlaylistTracks(playlist = playlist, fromIndex = fromIndex, toIndex = toIndex) }

    suspend fun getAvailableQualities(serverId: ServerId, song: Song): Result<ImmutableList<AudioQualityTier>> =
        withSource(serverId) { it.getAvailableQualities(song = song) }

    suspend fun getCoverArtCandidates(
        serverId: ServerId,
        coverArtId: String,
        sizePx: Int? = null,
    ): Result<List<ResolvedArtworkMedia>> =
        withSource(serverId) { it.resolveCoverArtCandidates(coverArtId = coverArtId, sizePx = sizePx) }

    suspend fun scrobble(serverId: ServerId, request: PluginScrobbleRequest): Result<Boolean> =
        withSource(serverId) { it.scrobble(request = request) }

    suspend fun getSimilarSongs(serverId: ServerId, song: Song, count: Int = 20): Result<ImmutableList<Song>> =
        withSource(serverId) { it.getSimilarSongs(song = song, count = count) }

    suspend fun getRandomSongs(
        serverId: ServerId,
        request: PluginRandomSongsRequest = PluginRandomSongsRequest(),
    ): Result<ImmutableList<Song>> =
        withSource(serverId) { it.getRandomSongs(request = request) }

    suspend fun listShares(serverId: ServerId): Result<ImmutableList<PluginShareRecord>> =
        withSource(serverId) { it.listShares() }

    suspend fun deleteShare(serverId: ServerId, shareId: String): Result<Boolean> =
        withSource(serverId) { it.deleteShare(shareId = shareId) }

    suspend fun getMusicFolders(serverId: ServerId): Result<ImmutableList<MusicFolder>> =
        withSource(serverId) { it.getMusicFolders() }

    suspend fun getGenres(serverId: ServerId): Result<ImmutableList<Genre>> =
        withSource(serverId) { it.getGenres() }

    suspend fun syncCatalogPage(serverId: ServerId, request: CatalogSyncPageRequest): Result<CatalogSyncPageResult> =
        withSource(serverId) { it.syncCatalogPage(request = request) }

    suspend fun getAnimatedArtwork(serverId: ServerId, album: Album): Result<PluginAnimatedArtworkSpec?> =
        withSource(serverId) { it.getAnimatedArtwork(album = album) }

    suspend fun getPlaybackContinuation(
        serverId: ServerId,
        song: Song,
        context: PluginPlaybackContinuationContext = PluginPlaybackContinuationContext(),
    ): Result<PluginPlaybackContinuationResult> =
        withSource(serverId) { it.getPlaybackContinuation(song = song, context = context) }
}

inline fun <reified T : Any> SourceRegistry.facet(serverId: ServerId): T? =
    facet(serverId, T::class.java)

private inline fun <R> SourceRegistry.withSource(
    serverId: ServerId,
    block: (MusicSource) -> Result<R>,
): Result<R> {
    val source = getSource(serverId)
        ?: return Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))
    return block(source)
}
