package com.amplayer.navidrome.core.pluginruntime.adapter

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
import com.amplayer.navidrome.core.pluginruntime.GeneratedPluginHostBuildInfo
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.pkg.ExtractedPluginPackage
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncPageResult
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginArtistInfo
import com.amplayer.navidrome.core.source.PluginArtistSectionPage
import com.amplayer.navidrome.core.source.PluginArtistSectionsResult
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginCustomSectionPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginPlaybackContinuationContext
import com.amplayer.navidrome.core.source.PluginPlaybackContinuationResult
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginPlaylistMetadataPatch
import com.amplayer.navidrome.core.source.PluginPlaylistReplaceRequest
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginRecommendTag
import com.amplayer.navidrome.core.source.PluginRecommendTagGroups
import com.amplayer.navidrome.core.source.PluginRemotePlayQueue
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.PluginSavePlayQueueRequest
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShareCreateOptions
import com.amplayer.navidrome.core.source.PluginShareLinkResult
import com.amplayer.navidrome.core.source.PluginShareRecord
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.PluginStructuredLyricLine
import com.amplayer.navidrome.core.source.PluginTopListGroup
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamResolutionHints
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Public facade for executing MusicFree `IPluginDefine` CommonJS scripts and `.zip` / `.wlxplugin`
 * packages inside [PluginJsEngine], delegating inspection, entity mapping, payload round-tripping,
 * catalog browsing, account mutations, podcasts/extensions, and media resolution to focused units.
 */
class MusicFreePluginAdapter(
    jsEngine: PluginJsEngine,
    limits: PluginWatchdogLimits = PluginWatchdogLimits(),
    clockMs: () -> Long = System::currentTimeMillis,
    encryptedStorage: PluginEncryptedStorage? = null,
    hostVersionProvider: () -> String = { DEFAULT_HOST_VERSION },
    languageProvider: () -> String = { currentHostLanguageTag() },
    deviceAudioCapabilitiesProvider: () -> DeviceAudioCapabilities = { DeviceAudioCapabilities() },
    diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    httpProxy: PluginHttpProxy? = null,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val payloadCodec = PluginPayloadCodec(json)
    private val entityMapper = PluginEntityMapper(payloadCodec)
    private val methodInvoker = PluginMethodInvoker(jsEngine, limits, encryptedStorage, languageProvider, json, diagnosticLogger, httpProxy, clockMs)
    private val inspector = PluginInspector(jsEngine, limits, hostVersionProvider, languageProvider, json)
    private val catalogDelegate = PluginCatalogDelegate(methodInvoker, entityMapper, payloadCodec)
    private val catalogSyncDelegate = PluginCatalogSyncDelegate(methodInvoker, entityMapper, payloadCodec)
    private val artistExtensionDelegate = PluginArtistExtensionDelegate(methodInvoker, entityMapper, payloadCodec)
    private val accountDelegate = PluginAccountLibraryDelegate(methodInvoker, entityMapper, payloadCodec, clockMs)
    private val parityMutationDelegate = PluginParityMutationDelegate(methodInvoker, entityMapper, payloadCodec)
    private val podcastAndExtDelegate = PluginPodcastAndExtensionsDelegate(methodInvoker, entityMapper, payloadCodec, catalogDelegate, accountDelegate)
    private val mediaDelegate = PluginMediaDelegate(methodInvoker, payloadCodec, clockMs, deviceAudioCapabilitiesProvider)

    fun setOpaqueCoverArtEnabled(serverId: ServerId, enabled: Boolean) = entityMapper.setOpaqueCoverArtEnabled(serverId, enabled)

    suspend fun inspectScript(sourceCode: String, srcUrl: String? = null, existingPluginIds: Set<String> = emptySet(), enforceMinHostVersion: Boolean = true): PluginPreviewInfo =
        inspectScriptWithAudit(sourceCode, srcUrl, existingPluginIds, enforceMinHostVersion).preview
    internal suspend fun inspectScriptWithAudit(sourceCode: String, srcUrl: String? = null, existingPluginIds: Set<String> = emptySet(), enforceMinHostVersion: Boolean = true): PluginInspectionAudit =
        inspector.inspectScriptWithAudit(sourceCode, srcUrl, existingPluginIds, enforceMinHostVersion)
    suspend fun inspectPackage(pkg: ExtractedPluginPackage, srcUrl: String? = null, existingPluginIds: Set<String> = emptySet(), enforceMinHostVersion: Boolean = true): PluginPreviewInfo =
        inspectPackageWithAudit(pkg, srcUrl, existingPluginIds, enforceMinHostVersion).preview
    internal suspend fun inspectPackageWithAudit(pkg: ExtractedPluginPackage, srcUrl: String? = null, existingPluginIds: Set<String> = emptySet(), enforceMinHostVersion: Boolean = true): PluginInspectionAudit =
        inspector.inspectPackageWithAudit(pkg, srcUrl, existingPluginIds, enforceMinHostVersion)
    internal fun currentLanguage(): String = methodInvoker.currentLanguage()
    internal fun relocalizePackageMetadata(
        current: com.amplayer.navidrome.core.source.InstalledPlugin,
        manifest: com.amplayer.navidrome.core.pluginruntime.pkg.PluginPackageManifest,
        locales: Map<String, Map<String, String>>,
    ): com.amplayer.navidrome.core.source.InstalledPlugin? = inspector.relocalizePackageMetadata(current, manifest, locales)

    suspend fun search(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        query: String, type: PluginSearchType, page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginSearchResult = catalogDelegate.search(pluginId, serverId, scriptCode, userVariables, query, type, page, codeBundle)

    suspend fun searchCustomTab(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        tab: PluginCustomSearchTab, query: String, page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginSearchResult = catalogDelegate.searchCustomTab(pluginId, serverId, scriptCode, userVariables, tab, query, page, codeBundle)

    suspend fun getSearchSuggestions(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>, query: String, codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<String> = catalogDelegate.getSearchSuggestions(pluginId, scriptCode, userVariables, query, codeBundle)

    suspend fun getAlbumInfo(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        album: Album, page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginAlbumDetail = catalogDelegate.getAlbumInfo(pluginId, serverId, scriptCode, userVariables, album, page, codeBundle)

    suspend fun getAlbumSongs(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        album: Album, page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Song> = getAlbumInfo(pluginId, serverId, scriptCode, userVariables, album, page, codeBundle).page

    suspend fun getMusicSheetInfo(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        playlist: Playlist, page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginPlaylistDetail = catalogDelegate.getMusicSheetInfo(pluginId, serverId, scriptCode, userVariables, playlist, page, codeBundle)

    suspend fun getPlaylistSongs(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        playlist: Playlist, page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Song> = getMusicSheetInfo(pluginId, serverId, scriptCode, userVariables, playlist, page, codeBundle).page

    suspend fun getTopLists(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>, codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<PluginTopListGroup> = catalogDelegate.getTopLists(pluginId, serverId, scriptCode, userVariables, codeBundle)

    suspend fun getTopListDetail(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        topList: Playlist, page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginPlaylistDetail = catalogDelegate.getTopListDetail(pluginId, serverId, scriptCode, userVariables, topList, page, codeBundle)

    suspend fun getArtistWorks(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        artist: Artist, type: PluginSearchType, page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginSearchResult = catalogDelegate.getArtistWorks(pluginId, serverId, scriptCode, userVariables, artist, type, page, codeBundle)

    suspend fun getArtistAlbums(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        artist: Artist, page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Album> = catalogDelegate.getArtistAlbums(pluginId, serverId, scriptCode, userVariables, artist, page, codeBundle)

    suspend fun getArtistSongs(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        artist: Artist, page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Song> = catalogDelegate.getArtistSongs(pluginId, serverId, scriptCode, userVariables, artist, page, codeBundle)

    suspend fun getArtistDetail(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        artist: Artist, page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginArtistDetail = catalogDelegate.getArtistDetail(pluginId, serverId, scriptCode, userVariables, artist, page, codeBundle)

    suspend fun getArtistInfo(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        artist: Artist, codeBundle: PluginCodeBundle? = null,
    ): PluginArtistInfo? = artistExtensionDelegate.getArtistInfo(pluginId, serverId, scriptCode, userVariables, artist, codeBundle)

    suspend fun getArtistSections(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        artist: Artist, codeBundle: PluginCodeBundle? = null,
    ): PluginArtistSectionsResult? = artistExtensionDelegate.getArtistSections(pluginId, serverId, scriptCode, userVariables, artist, codeBundle)

    suspend fun getArtistSectionItems(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        artist: Artist, sectionId: String, itemType: PluginItemType = PluginItemType.SONG,
        page: Int = 1, cursor: String? = null, codeBundle: PluginCodeBundle? = null,
    ): PluginArtistSectionPage = artistExtensionDelegate.getArtistSectionItems(
        pluginId, serverId, scriptCode, userVariables, artist, sectionId, itemType, page, cursor, codeBundle,
    )

    suspend fun getRecommendSheetTags(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>, codeBundle: PluginCodeBundle? = null,
    ): PluginRecommendTagGroups = catalogDelegate.getRecommendSheetTags(pluginId, scriptCode, userVariables, codeBundle)

    suspend fun getRecommendSheetsByTag(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        tag: PluginRecommendTag?, page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Playlist> = catalogDelegate.getRecommendSheetsByTag(pluginId, serverId, scriptCode, userVariables, tag, page, codeBundle)

    suspend fun importMusicSheet(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        urlLike: String, codeBundle: PluginCodeBundle? = null,
    ): PlaylistWithSongs = catalogDelegate.importMusicSheet(pluginId, serverId, scriptCode, userVariables, urlLike, codeBundle)

    suspend fun importMusicItem(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        urlLike: String, codeBundle: PluginCodeBundle? = null,
    ): Song = catalogDelegate.importMusicItem(pluginId, serverId, scriptCode, userVariables, urlLike, codeBundle)

    suspend fun getShareLink(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>,
        targetType: PluginShareTargetType, targetId: String, targetPayloadJson: String? = null,
        codeBundle: PluginCodeBundle? = null, options: PluginShareCreateOptions? = null,
    ): PluginShareLinkResult? = if (options != null) {
        catalogSyncDelegate.getShareLinkWithOptions(pluginId, scriptCode, userVariables, targetType, targetId, targetPayloadJson, options, codeBundle)
    } else {
        catalogDelegate.getShareLink(pluginId, scriptCode, userVariables, targetType, targetId, targetPayloadJson, codeBundle)
    }

    suspend fun getUserPlaylists(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        capabilities: SourceCapabilities, page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginUserPlaylistsPage = accountDelegate.getUserPlaylists(pluginId, serverId, scriptCode, userVariables, capabilities, page, codeBundle)

    suspend fun getUserLikedSongs(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Song> = accountDelegate.getUserLikedSongs(pluginId, serverId, scriptCode, userVariables, page, codeBundle)

    suspend fun getUserLikedSongIds(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>, codeBundle: PluginCodeBundle? = null,
    ): ImmutableSet<String> = accountDelegate.getUserLikedSongIds(pluginId, scriptCode, userVariables, codeBundle)

    suspend fun getUserSavedAlbums(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Album> = accountDelegate.getUserSavedAlbums(pluginId, serverId, scriptCode, userVariables, page, codeBundle)

    suspend fun getUserFollowedArtists(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        page: Int, codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Artist> = accountDelegate.getUserFollowedArtists(pluginId, serverId, scriptCode, userVariables, page, codeBundle)

    suspend fun getUserRecentSongs(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        limit: Int, codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<Song> = accountDelegate.getUserRecentSongs(pluginId, serverId, scriptCode, userVariables, limit, codeBundle)

    suspend fun getDailyRecommendSongs(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>, codeBundle: PluginCodeBundle? = null,
    ): PluginDailyRecommendSongs = accountDelegate.getDailyRecommendSongs(pluginId, serverId, scriptCode, userVariables, codeBundle)

    suspend fun getDailyRecommendPlaylists(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>, codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<Playlist> = accountDelegate.getDailyRecommendPlaylists(pluginId, serverId, scriptCode, userVariables, codeBundle)

    suspend fun getPersonalFm(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>, codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<Song> = accountDelegate.getPersonalFm(pluginId, serverId, scriptCode, userVariables, codeBundle)

    suspend fun setSongLiked(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>,
        song: Song, liked: Boolean, codeBundle: PluginCodeBundle? = null,
    ): Boolean = accountDelegate.setSongLiked(pluginId, scriptCode, userVariables, song, liked, codeBundle)

    suspend fun setSongRating(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>,
        song: Song, rating: Int, codeBundle: PluginCodeBundle? = null,
    ): Boolean = accountDelegate.setSongRating(pluginId, scriptCode, userVariables, song, rating, codeBundle)

    suspend fun getPlayQueue(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): PluginRemotePlayQueue? = accountDelegate.getPlayQueue(pluginId, serverId, scriptCode, userVariables, codeBundle)

    suspend fun savePlayQueue(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>,
        request: PluginSavePlayQueueRequest, codeBundle: PluginCodeBundle? = null,
    ): Boolean = accountDelegate.savePlayQueue(pluginId, scriptCode, userVariables, request, codeBundle)

    suspend fun checkCollectionSaved(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>,
        type: PluginCollectionType, targetId: String, targetPayloadJson: String? = null, codeBundle: PluginCodeBundle? = null,
    ): Boolean = accountDelegate.checkCollectionSaved(pluginId, scriptCode, userVariables, type, targetId, targetPayloadJson, codeBundle)

    suspend fun setCollectionSaved(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>,
        type: PluginCollectionType, targetId: String, saved: Boolean, targetPayloadJson: String? = null, codeBundle: PluginCodeBundle? = null,
    ): Boolean = accountDelegate.setCollectionSaved(pluginId, scriptCode, userVariables, type, targetId, saved, targetPayloadJson, codeBundle)

    suspend fun createPlaylist(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        request: PluginPlaylistCreateRequest, capabilities: SourceCapabilities, codeBundle: PluginCodeBundle? = null,
    ): Playlist = accountDelegate.createPlaylist(pluginId, serverId, scriptCode, userVariables, request, capabilities, codeBundle)

    suspend fun deletePlaylist(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>, playlist: Playlist, codeBundle: PluginCodeBundle? = null,
    ) = accountDelegate.deletePlaylist(pluginId, scriptCode, userVariables, playlist, codeBundle)

    suspend fun addSongsToPlaylist(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>,
        playlist: Playlist, songs: List<Song>, codeBundle: PluginCodeBundle? = null,
    ) = accountDelegate.addSongsToPlaylist(pluginId, scriptCode, userVariables, playlist, songs, codeBundle)

    suspend fun removeSongsFromPlaylist(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>,
        playlist: Playlist, songs: List<Song>, codeBundle: PluginCodeBundle? = null, songIndexes: List<Int> = emptyList(),
    ) = if (songIndexes.isNotEmpty()) {
        parityMutationDelegate.removeSongsFromPlaylistWithIndexes(pluginId, scriptCode, userVariables, playlist, songs, songIndexes, codeBundle)
    } else {
        accountDelegate.removeSongsFromPlaylist(pluginId, scriptCode, userVariables, playlist, songs, codeBundle)
    }

    suspend fun renamePlaylist(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        playlist: Playlist, newTitle: String, codeBundle: PluginCodeBundle? = null,
    ): Playlist = accountDelegate.renamePlaylist(pluginId, serverId, scriptCode, userVariables, playlist, newTitle, codeBundle)

    suspend fun reorderPlaylistTracks(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>,
        playlist: Playlist, fromIndex: Int, toIndex: Int, codeBundle: PluginCodeBundle? = null,
    ) = accountDelegate.reorderPlaylistTracks(pluginId, scriptCode, userVariables, playlist, fromIndex, toIndex, codeBundle)

    suspend fun getPodcastInfo(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        podcast: Podcast, page: Int = 1, sortOrder: PodcastEpisodeSortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST, codeBundle: PluginCodeBundle? = null,
    ): PluginPodcastDetail = podcastAndExtDelegate.getPodcastInfo(pluginId, serverId, scriptCode, userVariables, podcast, page, sortOrder, codeBundle)

    suspend fun getPodcastEpisodes(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        podcast: Podcast, page: Int = 1, sortOrder: PodcastEpisodeSortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST, codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Song> = podcastAndExtDelegate.getPodcastEpisodes(pluginId, serverId, scriptCode, userVariables, podcast, page, sortOrder, codeBundle)

    suspend fun getUserSubscribedPodcasts(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        page: Int = 1, codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Podcast> = podcastAndExtDelegate.getUserSubscribedPodcasts(pluginId, serverId, scriptCode, userVariables, page, codeBundle)

    suspend fun getRecommendPodcasts(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        page: Int = 1, codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Podcast> = podcastAndExtDelegate.getRecommendPodcasts(pluginId, serverId, scriptCode, userVariables, page, codeBundle)

    suspend fun getLibrarySections(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>,
        fallbackSections: ImmutableList<PluginLibrarySectionSpec>, codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<PluginLibrarySectionSpec> = podcastAndExtDelegate.getLibrarySections(pluginId, scriptCode, userVariables, fallbackSections, codeBundle)

    suspend fun getLibrarySectionItems(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        section: PluginLibrarySectionSpec, page: Int = 1, codeBundle: PluginCodeBundle? = null,
    ): PluginCustomSectionPage = podcastAndExtDelegate.getLibrarySectionItems(pluginId, serverId, scriptCode, userVariables, section, page, codeBundle)

    suspend fun loadHomeFeed(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>,
        capabilities: SourceCapabilities, isLoggedIn: Boolean = false, codeBundle: PluginCodeBundle? = null,
    ): PluginHomeShelfFeed = podcastAndExtDelegate.loadHomeFeed(pluginId, serverId, scriptCode, userVariables, capabilities, isLoggedIn, codeBundle)

    suspend fun getMediaSource(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>, song: Song, qualityTier: AudioQualityTier,
        cachePolicyDefault: StreamCachePolicy = StreamCachePolicy.NO_STORE, audioByteCachePolicyDefault: StreamCachePolicy = StreamCachePolicy.ALLOW,
        codeBundle: PluginCodeBundle? = null, networkPolicy: PluginNetworkPolicy = PluginNetworkPolicy.UNRESTRICTED,
        forceRefresh: Boolean = false, hasAcquireDrmLicenseHook: Boolean? = null, hints: StreamResolutionHints? = null,
    ): ResolvedStreamMedia? = mediaDelegate.getMediaSource(
        pluginId, scriptCode, userVariables, song, qualityTier, cachePolicyDefault, audioByteCachePolicyDefault,
        codeBundle, networkPolicy, forceRefresh, hasAcquireDrmLicenseHook, hints,
    )
    suspend fun acquireDrmLicense(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>, request: PluginDrmLicenseRequest, codeBundle: PluginCodeBundle? = null,
    ): ByteArray = mediaDelegate.acquireDrmLicense(pluginId, scriptCode, userVariables, request, codeBundle)
    suspend fun getLyric(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>,
        song: Song, sourceLabel: String? = null, codeBundle: PluginCodeBundle? = null,
    ): PluginRawLyrics? = mediaDelegate.getLyric(pluginId, scriptCode, userVariables, song, sourceLabel, codeBundle)
    suspend fun getAvailableQualities(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>,
        song: Song, supportsQualityCatalog: Boolean, codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<AudioQualityTier> = mediaDelegate.getAvailableQualities(pluginId, scriptCode, userVariables, song, supportsQualityCatalog, codeBundle)
    fun resolveArtwork(
        coverArtId: String, sizePx: Int? = null, requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
        userVariables: Map<String, String> = emptyMap(), storageLookup: (String) -> String? = { null },
    ): ResolvedArtworkMedia? = mediaDelegate.resolveArtwork(coverArtId, sizePx, requestHeaders, userVariables, storageLookup)
    suspend fun getCoverArt(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>, coverArtId: String, sizePx: Int? = null,
        requestHeaders: List<PluginRequestHeaderRule> = emptyList(), storageLookup: (String) -> String? = { null }, codeBundle: PluginCodeBundle? = null,
    ): List<ResolvedArtworkMedia> = mediaDelegate.getCoverArt(pluginId, scriptCode, userVariables, coverArtId, sizePx, requestHeaders, storageLookup, codeBundle)
    suspend fun getAnimatedArtwork(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>, album: Album,
        requestHeaders: List<PluginRequestHeaderRule> = emptyList(), storageLookup: (String) -> String? = { null }, codeBundle: PluginCodeBundle? = null,
    ): PluginAnimatedArtworkSpec? = mediaDelegate.getAnimatedArtwork(pluginId, scriptCode, userVariables, album, requestHeaders, storageLookup, codeBundle)
    suspend fun scrobble(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>, request: PluginScrobbleRequest, codeBundle: PluginCodeBundle? = null,
    ): Boolean = parityMutationDelegate.scrobble(pluginId, scriptCode, userVariables, request, codeBundle)
    suspend fun getSimilarSongs(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>, song: Song, count: Int = 20, codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<Song> = catalogSyncDelegate.getSimilarSongs(pluginId, serverId, scriptCode, userVariables, song, count, codeBundle)
    suspend fun getPlaybackContinuation(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>, song: Song,
        context: PluginPlaybackContinuationContext = PluginPlaybackContinuationContext(), codeBundle: PluginCodeBundle? = null,
    ): PluginPlaybackContinuationResult = catalogSyncDelegate.getPlaybackContinuation(pluginId, serverId, scriptCode, userVariables, song, context, codeBundle)
    suspend fun getRandomSongs(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>, request: PluginRandomSongsRequest = PluginRandomSongsRequest(), codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<Song> = catalogSyncDelegate.getRandomSongs(pluginId, serverId, scriptCode, userVariables, request, codeBundle)
    suspend fun updatePlaylistMetadata(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>, playlist: Playlist, patch: PluginPlaylistMetadataPatch, codeBundle: PluginCodeBundle? = null,
    ): Playlist = parityMutationDelegate.updatePlaylistMetadata(pluginId, serverId, scriptCode, userVariables, playlist, patch, codeBundle)
    suspend fun replacePlaylistTracks(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>, playlist: Playlist, songs: List<Song>, request: PluginPlaylistReplaceRequest = PluginPlaylistReplaceRequest(), codeBundle: PluginCodeBundle? = null,
    ): PlaylistWithSongs = parityMutationDelegate.replacePlaylistTracks(pluginId, serverId, scriptCode, userVariables, playlist, songs, request, codeBundle)
    suspend fun listShares(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>, codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<PluginShareRecord> = catalogSyncDelegate.listShares(pluginId, serverId, scriptCode, userVariables, codeBundle)
    suspend fun deleteShare(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>, shareId: String, codeBundle: PluginCodeBundle? = null,
    ): Boolean = catalogSyncDelegate.deleteShare(pluginId, scriptCode, userVariables, shareId, codeBundle)
    suspend fun getMusicFolders(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>, codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<MusicFolder> = catalogSyncDelegate.getMusicFolders(pluginId, serverId, scriptCode, userVariables, codeBundle)
    suspend fun getGenres(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>, codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<Genre> = catalogSyncDelegate.getGenres(pluginId, serverId, scriptCode, userVariables, codeBundle)
    suspend fun syncCatalogPage(
        pluginId: String, serverId: ServerId, scriptCode: String, userVariables: Map<String, String>, request: CatalogSyncPageRequest, codeBundle: PluginCodeBundle? = null,
    ): CatalogSyncPageResult = catalogSyncDelegate.syncCatalogPage(pluginId, serverId, scriptCode, userVariables, request, codeBundle)
    suspend fun callMethod(
        pluginId: String, scriptCode: String, userVariables: Map<String, String>,
        methodPath: String, args: JsonArray, codeBundle: PluginCodeBundle? = null,
    ): JsonElement = methodInvoker.callMethod(pluginId, scriptCode, userVariables, methodPath, args, codeBundle)
    internal fun mapPodcastEpisode(
        serverId: ServerId, raw: JsonObject, defaultPodcast: Podcast? = null, defaultTrackNumber: Int? = null,
    ): Song? = entityMapper.mapPodcastEpisode(serverId, raw, defaultPodcast, defaultTrackNumber)
    internal fun encodePayloadSafely(raw: JsonObject): String = payloadCodec.encodePayloadSafely(raw)

    companion object {
        const val DEFAULT_HOST_VERSION: String = GeneratedPluginHostBuildInfo.HOST_VERSION_NAME
        fun currentHostLanguageTag(locale: Locale = Locale.getDefault()): String = PluginPayloadCodec.currentHostLanguageTag(locale)
        internal fun parseStructuredLyricLines(element: JsonElement?): List<PluginStructuredLyricLine> = PluginMediaDelegate.parseStructuredLyricLines(element)
        internal fun buildDeterministicPluginId(prefix: String, rawName: String): String = PluginPayloadCodec.buildDeterministicPluginId(prefix, rawName)
        internal fun sha256Hex(text: String): String = PluginPayloadCodec.sha256Hex(text)
        internal fun sha256BytesHex(bytes: ByteArray): String = PluginPayloadCodec.sha256BytesHex(bytes)
        internal fun encodeLocalesJson(locales: Map<String, Map<String, String>>): String? = PluginPayloadCodec.encodeLocalesJson(locales)
        internal fun translateWithLocales(raw: String?, locales: Map<String, Map<String, String>>, language: String): String? = PluginPayloadCodec.translateWithLocales(raw, locales, language)
        internal fun normalizeHttpUrl(raw: String?): String? = PluginPayloadCodec.normalizeHttpUrl(raw)
        internal fun parseStringMap(obj: JsonObject?): Map<String, String> = PluginPayloadCodec.parseStringMap(obj)
    }
}
