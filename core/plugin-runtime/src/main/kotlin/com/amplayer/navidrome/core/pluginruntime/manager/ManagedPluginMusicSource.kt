package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.PluginShareUrlExtractor
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.PluginRequestHeadersMatcher
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginScriptException
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogTimeoutException
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginArtistInfo
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginCustomSectionPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginRecommendTag
import com.amplayer.navidrome.core.source.PluginRecommendTagGroups
import com.amplayer.navidrome.core.source.PluginRemotePlayQueue
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSavePlayQueueRequest
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShareLinkResult
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.PluginSourceException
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
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal data class ResolvedEnhancerContext(
    val info: PluginLxEnhancerInfo,
    val codeBundle: PluginCodeBundle,
    val byteCachePolicy: StreamCachePolicy,
    val requestHeaders: List<PluginRequestHeaderRule>,
)

/**
 * [MusicSource] backed by an installed primary plugin record.
 *
 * Code bundles are loaded lazily through [bundleProvider] rather than retained as fields so
 * `PluginManager.trimMemory()` frees raw JS/module strings from the main-process heap immediately.
 */
internal class ManagedPluginMusicSource(
    private val pluginSnapshot: InstalledPlugin,
    private val bundleProvider: () -> PluginCodeBundle,
    private val jsEngine: PluginJsEngine,
    private val musicFreeAdapter: MusicFreePluginAdapter,
    private val lxEnhancerAdapter: LxEnhancerAdapter,
    private val authCoordinator: PluginAuthCoordinator,
    private val snapshotCacheStore: PluginSnapshotCacheStore?,
    private val encryptedStorage: PluginEncryptedStorage?,
    private val json: Json,
    private val resolveActiveScope: (ServerId) -> Pair<String, String>?,
    private val resolveAttachedEnhancer: (String) -> ResolvedEnhancerContext?,
    private val deviceAudioCapabilitiesProvider: () -> DeviceAudioCapabilities = { DeviceAudioCapabilities() },
) : MusicSource {

    override val serverId: ServerId = pluginSnapshot.serverId
    override val displayName: String = pluginSnapshot.name
    override val capabilities: SourceCapabilities = pluginSnapshot.capabilities
    override val supportedSearchTypes: ImmutableSet<PluginSearchType> = pluginSnapshot.supportedSearchTypes
    override val librarySections: ImmutableList<PluginLibrarySectionSpec> = pluginSnapshot.librarySections
    override val hiddenLibraryCategories: ImmutableList<String> = pluginSnapshot.hiddenLibraryCategories
    override val customSearchTabs: ImmutableList<PluginCustomSearchTab> = pluginSnapshot.customSearchTabs

    private fun vars(): Map<String, String> = authCoordinator.getUserVariables(pluginSnapshot.pluginId)

    private fun accountScope(): String = PluginSnapshotCacheStore.accountScopeKey(pluginSnapshot.authState)

    private fun isScopeStillActive(scopeBefore: String): Boolean =
        resolveActiveScope(serverId)?.second == scopeBefore

    override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> {
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.loadHomeFeed(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                capabilities = capabilities,
                isLoggedIn = pluginSnapshot.authState.loggedIn,
                codeBundle = bundle,
            )
        }.onSuccess { feed ->
            if (!feed.isEmpty && isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.saveHomeFeed(pluginSnapshot.pluginId, scopeBefore, feed)
            }
        }
    }

    override suspend fun search(
        query: String,
        type: PluginSearchType,
        page: Int,
    ): Result<PluginSearchResult> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.search(
            pluginId = pluginSnapshot.pluginId,
            serverId = serverId,
            scriptCode = bundle.entryCode,
            userVariables = vars(),
            query = query,
            type = type,
            page = page,
            codeBundle = bundle,
        )
    }

    override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.getAlbumInfo(
            pluginId = pluginSnapshot.pluginId,
            serverId = serverId,
            scriptCode = bundle.entryCode,
            userVariables = vars(),
            album = album,
            page = page,
            codeBundle = bundle,
        )
    }

    override suspend fun getAlbumSongs(album: Album, page: Int): Result<PluginCatalogPage<Song>> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.getAlbumSongs(
            pluginId = pluginSnapshot.pluginId,
            serverId = serverId,
            scriptCode = bundle.entryCode,
            userVariables = vars(),
            album = album,
            page = page,
            codeBundle = bundle,
        )
    }

    override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> =
        if (playlist.isSmart && capabilities.supportsTopLists) {
            getTopListDetail(playlist, page).recoverCatching {
                val bundle = bundleProvider()
                musicFreeAdapter.getMusicSheetInfo(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = bundle.entryCode,
                    userVariables = vars(),
                    playlist = playlist,
                    page = page,
                    codeBundle = bundle,
                )
            }
        } else {
            runSuspendCatching {
                val bundle = bundleProvider()
                musicFreeAdapter.getMusicSheetInfo(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = bundle.entryCode,
                    userVariables = vars(),
                    playlist = playlist,
                    page = page,
                    codeBundle = bundle,
                )
            }
        }

    override suspend fun getPlaylistSongs(playlist: Playlist, page: Int): Result<PluginCatalogPage<Song>> =
        getPlaylistDetail(playlist = playlist, page = page).map { detail ->
            PluginCatalogPage(
                items = detail.songs,
                page = detail.page.page,
                isEnd = detail.songsIsEnd,
            )
        }

    override suspend fun getArtistDetail(artist: Artist, page: Int): Result<PluginArtistDetail> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.getArtistDetail(
            pluginId = pluginSnapshot.pluginId,
            serverId = serverId,
            scriptCode = bundle.entryCode,
            userVariables = vars(),
            artist = artist,
            page = page,
            codeBundle = bundle,
        )
    }

    override suspend fun getArtistInfo(artist: Artist): Result<PluginArtistInfo?> {
        if (!capabilities.supportsArtistInfo) return super.getArtistInfo(artist)
        return try {
            val bundle = bundleProvider()
            Result.success(
                musicFreeAdapter.getArtistInfo(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = bundle.entryCode,
                    userVariables = vars(),
                    artist = artist,
                    codeBundle = bundle,
                ),
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun getArtistWorks(
        artist: Artist,
        type: PluginSearchType,
        page: Int,
    ): Result<PluginSearchResult> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.getArtistWorks(
            pluginId = pluginSnapshot.pluginId,
            serverId = serverId,
            scriptCode = bundle.entryCode,
            userVariables = vars(),
            artist = artist,
            type = type,
            page = page,
            codeBundle = bundle,
        )
    }

    override suspend fun getArtistAlbums(
        artist: Artist,
        page: Int,
    ): Result<PluginCatalogPage<Album>> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.getArtistAlbums(
            pluginId = pluginSnapshot.pluginId,
            serverId = serverId,
            scriptCode = bundle.entryCode,
            userVariables = vars(),
            artist = artist,
            page = page,
            codeBundle = bundle,
        )
    }

    override suspend fun getArtistSongs(
        artist: Artist,
        page: Int,
    ): Result<PluginCatalogPage<Song>> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.getArtistSongs(
            pluginId = pluginSnapshot.pluginId,
            serverId = serverId,
            scriptCode = bundle.entryCode,
            userVariables = vars(),
            artist = artist,
            page = page,
            codeBundle = bundle,
        )
    }

    override suspend fun getSearchSuggestions(query: String): Result<ImmutableList<String>> {
        if (!capabilities.supportsSearchSuggestions) return super.getSearchSuggestions(query)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getSearchSuggestions(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                query = query,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun getRecommendSheetTags(): Result<PluginRecommendTagGroups> {
        if (!capabilities.supportsRecommendSheets) return super.getRecommendSheetTags()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getRecommendSheetTags(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                codeBundle = bundle,
            )
        }
    }

    override suspend fun getRecommendSheetsByTag(
        tag: PluginRecommendTag?,
        page: Int,
    ): Result<PluginCatalogPage<Playlist>> {
        if (!capabilities.supportsRecommendSheets) return super.getRecommendSheetsByTag(tag, page)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getRecommendSheetsByTag(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                tag = tag,
                page = page,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun getTopLists(): Result<ImmutableList<PluginTopListGroup>> {
        if (!capabilities.supportsTopLists) return super.getTopLists()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getTopLists(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                codeBundle = bundle,
            )
        }
    }

    override suspend fun getTopListDetail(topList: Playlist, page: Int): Result<PluginPlaylistDetail> {
        if (!capabilities.supportsTopLists) return super.getTopListDetail(topList, page)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getTopListDetail(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                topList = topList,
                page = page,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun importMusicSheet(urlLike: String): Result<PlaylistWithSongs> {
        if (!capabilities.supportsImportLink) return super.importMusicSheet(urlLike)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.importMusicSheet(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                urlLike = urlLike,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun importMusicItem(urlLike: String): Result<Song> {
        if (!capabilities.supportsImportLink) return super.importMusicItem(urlLike)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.importMusicItem(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                urlLike = urlLike,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun getShareLink(
        targetType: PluginShareTargetType,
        targetId: String,
        targetPayloadJson: String?,
    ): Result<PluginShareLinkResult?> {
        if (capabilities.supportsShareLink) {
            return runSuspendCatching {
                val bundle = bundleProvider()
                musicFreeAdapter.getShareLink(
                    pluginId = pluginSnapshot.pluginId,
                    scriptCode = bundle.entryCode,
                    userVariables = vars(),
                    targetType = targetType,
                    targetId = targetId,
                    targetPayloadJson = targetPayloadJson,
                    codeBundle = bundle,
                ) ?: PluginShareUrlExtractor.extractShareUrl(targetPayloadJson)
                    ?.let { PluginShareLinkResult(url = it) }
            }
        }
        val payloadUrl = PluginShareUrlExtractor.extractShareUrl(targetPayloadJson)
        return Result.success(payloadUrl?.let { PluginShareLinkResult(url = it) })
    }

    override suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier,
        forceRefresh: Boolean,
    ): ResolvedStreamMedia? = resolveStream(
        song = song,
        qualityTier = qualityTier,
        hints = StreamResolutionHints(forceRefresh = forceRefresh),
    )

    override suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier,
        hints: StreamResolutionHints,
    ): ResolvedStreamMedia? {
        val effectiveHints = hints.copy(
            deviceAudioCapabilities = hints.deviceAudioCapabilities ?: deviceAudioCapabilitiesProvider(),
            excludeCodecs = hints.normalizedExcludeCodecs(),
        )
        val primaryBytePolicy = if (capabilities.supportsStreamCache &&
            pluginSnapshot.defaultAudioByteCachePolicy == StreamCachePolicy.ALLOW
        ) {
            StreamCachePolicy.ALLOW
        } else {
            StreamCachePolicy.NO_STORE
        }

        if (!song.isPodcastEpisode && effectiveHints.sabr?.isReloadRequest != true) {
            resolveAttachedEnhancer(pluginSnapshot.pluginId)
                ?.let { (enhancerInfo, enhancerBundle, enhancerBytePolicy, enhancerRules) ->
                    val effectiveLxBytePolicy = if (primaryBytePolicy == StreamCachePolicy.NO_STORE ||
                        enhancerBytePolicy == StreamCachePolicy.NO_STORE
                    ) {
                        StreamCachePolicy.NO_STORE
                    } else {
                        StreamCachePolicy.ALLOW
                    }
                    val enhanced = try {
                        lxEnhancerAdapter.resolveStream(
                            enhancerInfo = enhancerInfo,
                            scriptCode = enhancerBundle.entryCode,
                            song = song,
                            qualityTier = qualityTier,
                            defaultAudioByteCachePolicy = effectiveLxBytePolicy,
                            codeBundle = enhancerBundle,
                            userVariables = authCoordinator.getUserVariables(enhancerInfo.pluginId),
                        )
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Throwable) {
                        null
                    }
                    if (enhanced != null) {
                        return mergeEnhancedStreamRequestHeaders(
                            stream = enhanced,
                            primaryRules = pluginSnapshot.requestHeaders,
                            enhancerPluginId = enhancerInfo.pluginId,
                            enhancerRules = enhancerRules,
                        )
                    }
                }
        }

        val primaryStream = try {
            val bundle = bundleProvider()
            musicFreeAdapter.getMediaSource(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                song = song,
                qualityTier = qualityTier,
                cachePolicyDefault = pluginSnapshot.defaultUrlCachePolicy,
                audioByteCachePolicyDefault = primaryBytePolicy,
                codeBundle = bundle,
                networkPolicy = pluginSnapshot.networkPolicy,
                forceRefresh = effectiveHints.forceRefresh,
                hints = effectiveHints,
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (timeout: PluginWatchdogTimeoutException) {
            throw PluginSourceException(
                code = PluginErrorCode.TIMEOUT,
                message = timeout.message ?: "Plugin stream resolution timed out",
                cause = timeout,
            )
        } catch (structured: PluginSourceException) {
            throw structured
        } catch (scriptErr: PluginScriptException) {
            throw PluginSourceException(
                code = PluginErrorCode.fromWireKey(scriptErr.errorCode) ?: PluginErrorCode.SCRIPT_ERROR,
                message = scriptErr.message ?: "Plugin stream resolution failed",
                cause = scriptErr,
            )
        } catch (unexpected: Exception) {
            throw PluginSourceException(
                code = PluginErrorCode.SCRIPT_ERROR,
                message = unexpected.message ?: "Plugin stream resolution failed",
                cause = unexpected,
            )
        }
        return primaryStream?.let { mergeStreamRequestHeaders(it, pluginSnapshot.requestHeaders) }
    }

    internal suspend fun acquireDrmLicense(request: PluginDrmLicenseRequest): Result<ByteArray> = try {
        val bundle = bundleProvider()
        Result.success(
            musicFreeAdapter.acquireDrmLicense(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                request = request,
                codeBundle = bundle,
            ),
        )
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (t: Throwable) {
        Result.failure(t)
    }

    override suspend fun resolveArtwork(
        coverArtId: String,
        sizePx: Int?,
    ): ResolvedArtworkMedia? = musicFreeAdapter.resolveArtwork(
        coverArtId = coverArtId,
        sizePx = sizePx,
        requestHeaders = pluginSnapshot.requestHeaders,
        userVariables = vars(),
        storageLookup = { key -> encryptedStorage?.getString(pluginSnapshot.pluginId, key) },
    )

    override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics? {
        if (capabilities.supportsLyrics) {
            val primary = runSuspendCatching {
                val bundle = bundleProvider()
                musicFreeAdapter.getLyric(
                    pluginId = pluginSnapshot.pluginId,
                    scriptCode = bundle.entryCode,
                    userVariables = vars(),
                    song = song,
                    sourceLabel = pluginSnapshot.name,
                    codeBundle = bundle,
                )
            }.getOrNull()
            if (primary != null && !primary.isEmpty) return primary
        }
        if (!song.isPodcastEpisode) {
            resolveAttachedEnhancer(pluginSnapshot.pluginId)?.let { (enhancerInfo, enhancerBundle, _, _) ->
                return runSuspendCatching {
                    lxEnhancerAdapter.fetchLyrics(
                        enhancerInfo = enhancerInfo,
                        scriptCode = enhancerBundle.entryCode,
                        song = song,
                        codeBundle = enhancerBundle,
                        userVariables = authCoordinator.getUserVariables(enhancerInfo.pluginId),
                    )
                }.getOrNull()
            }
        }
        return null
    }

    override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> {
        if (!capabilities.supportsUserPlaylists) return super.getUserPlaylists(page)
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getUserPlaylists(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                capabilities = capabilities,
                page = page,
                codeBundle = bundle,
            )
        }.onSuccess { resultPage ->
            if (page == 1 && isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.saveUserPlaylists(pluginSnapshot.pluginId, scopeBefore, resultPage)
            }
        }
    }

    override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> {
        if (!capabilities.supportsUserLikedSongs) return super.getUserLikedSongs(page)
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getUserLikedSongs(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                page = page,
                codeBundle = bundle,
            )
        }.onSuccess { resultPage ->
            if (page == 1 && isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.saveLikedSongs(pluginSnapshot.pluginId, scopeBefore, resultPage)
            }
        }
    }

    override suspend fun getUserLikedSongIds(): Result<ImmutableSet<String>> {
        if (!capabilities.supportsUserLikedSongs) return super.getUserLikedSongIds()
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getUserLikedSongIds(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                codeBundle = bundle,
            )
        }.onSuccess { ids ->
            if (isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.saveLikedSongIds(pluginSnapshot.pluginId, scopeBefore, ids)
            }
        }
    }

    override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> {
        if (!capabilities.supportsUserSavedAlbums) return super.getUserSavedAlbums(page)
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getUserSavedAlbums(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                page = page,
                codeBundle = bundle,
            )
        }.onSuccess { resultPage ->
            if (page == 1 && isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.saveSavedAlbums(pluginSnapshot.pluginId, scopeBefore, resultPage)
            }
        }
    }

    override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> {
        if (!capabilities.supportsUserFollowedArtists) return super.getUserFollowedArtists(page)
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getUserFollowedArtists(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                page = page,
                codeBundle = bundle,
            )
        }.onSuccess { resultPage ->
            if (page == 1 && isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.saveFollowedArtists(pluginSnapshot.pluginId, scopeBefore, resultPage)
            }
        }
    }

    override suspend fun getUserRecentSongs(limit: Int): Result<ImmutableList<Song>> {
        if (!capabilities.supportsUserRecentSongs) return super.getUserRecentSongs(limit)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getUserRecentSongs(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                limit = limit,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> {
        if (!capabilities.supportsDailyRecommendSongs) return super.getDailyRecommendSongs()
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getDailyRecommendSongs(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                codeBundle = bundle,
            )
        }.onSuccess { daily ->
            if (!daily.isEmpty && isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.saveDailyRecommendSongs(pluginSnapshot.pluginId, scopeBefore, daily)
            }
        }
    }

    override suspend fun getDailyRecommendPlaylists(): Result<ImmutableList<Playlist>> {
        if (!capabilities.supportsDailyRecommendPlaylists) return super.getDailyRecommendPlaylists()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getDailyRecommendPlaylists(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                codeBundle = bundle,
            )
        }
    }

    override suspend fun getPersonalFm(): Result<ImmutableList<Song>> {
        if (!capabilities.supportsPersonalFm) return super.getPersonalFm()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getPersonalFm(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                codeBundle = bundle,
            )
        }
    }

    override suspend fun setSongLiked(song: Song, liked: Boolean): Result<Boolean> {
        if (!capabilities.supportsSongLikeMutation) return super.setSongLiked(song, liked)
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.setSongLiked(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                song = song,
                liked = liked,
                codeBundle = bundle,
            )
        }.onSuccess {
            if (isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.invalidateLikedSongs(pluginSnapshot.pluginId, scopeBefore)
            }
        }
    }

    override suspend fun setSongRating(song: Song, rating: Int): Result<Boolean> {
        if (!capabilities.supportsSongRating) return super.setSongRating(song, rating)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.setSongRating(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                song = song,
                rating = rating,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun getPlayQueue(): Result<PluginRemotePlayQueue?> {
        if (!capabilities.supportsRemotePlayQueue) return super.getPlayQueue()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getPlayQueue(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                codeBundle = bundle,
            )
        }
    }

    override suspend fun savePlayQueue(request: PluginSavePlayQueueRequest): Result<Boolean> {
        if (!capabilities.supportsRemotePlayQueue) return super.savePlayQueue(request)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.savePlayQueue(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                request = request,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun checkCollectionSaved(type: PluginCollectionType, targetId: String): Result<Boolean> =
        checkCollectionSaved(type = type, targetId = targetId, targetPayloadJson = null)

    override suspend fun checkCollectionSaved(
        type: PluginCollectionType,
        targetId: String,
        targetPayloadJson: String?,
    ): Result<Boolean> {
        if (!capabilities.supportsCollectionSaveMutation) return super.checkCollectionSaved(type, targetId)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.checkCollectionSaved(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                type = type,
                targetId = targetId,
                targetPayloadJson = targetPayloadJson,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun setCollectionSaved(
        type: PluginCollectionType,
        targetId: String,
        saved: Boolean,
    ): Result<Boolean> = setCollectionSaved(
        type = type,
        targetId = targetId,
        saved = saved,
        targetPayloadJson = null,
    )

    override suspend fun setCollectionSaved(
        type: PluginCollectionType,
        targetId: String,
        saved: Boolean,
        targetPayloadJson: String?,
    ): Result<Boolean> {
        if (!capabilities.supportsCollectionSaveMutation) return super.setCollectionSaved(type, targetId, saved)
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.setCollectionSaved(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                type = type,
                targetId = targetId,
                saved = saved,
                targetPayloadJson = targetPayloadJson,
                codeBundle = bundle,
            )
        }.onSuccess {
            if (isScopeStillActive(scopeBefore)) {
                when (type) {
                    PluginCollectionType.ALBUM ->
                        snapshotCacheStore?.invalidateSavedAlbums(pluginSnapshot.pluginId, scopeBefore)
                    PluginCollectionType.PLAYLIST ->
                        snapshotCacheStore?.invalidateUserPlaylists(pluginSnapshot.pluginId, scopeBefore)
                    PluginCollectionType.ARTIST ->
                        snapshotCacheStore?.invalidateFollowedArtists(pluginSnapshot.pluginId, scopeBefore)
                    PluginCollectionType.PODCAST ->
                        snapshotCacheStore?.invalidateSubscribedPodcasts(pluginSnapshot.pluginId, scopeBefore)
                }
            }
        }
    }

    override suspend fun getPodcastDetail(
        podcast: Podcast,
        page: Int,
        sortOrder: PodcastEpisodeSortOrder,
    ): Result<PluginPodcastDetail> {
        if (!capabilities.supportsPodcasts) return super.getPodcastDetail(podcast, page, sortOrder)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getPodcastInfo(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                podcast = podcast,
                page = page,
                sortOrder = sortOrder,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun getPodcastEpisodes(
        podcast: Podcast,
        page: Int,
        sortOrder: PodcastEpisodeSortOrder,
    ): Result<PluginCatalogPage<Song>> {
        if (!capabilities.supportsPodcasts) return super.getPodcastEpisodes(podcast, page, sortOrder)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getPodcastEpisodes(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                podcast = podcast,
                page = page,
                sortOrder = sortOrder,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun getUserSubscribedPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> {
        if (!capabilities.supportsUserSubscribedPodcasts) return super.getUserSubscribedPodcasts(page)
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getUserSubscribedPodcasts(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                page = page,
                codeBundle = bundle,
            )
        }.onSuccess { resultPage ->
            if (page == 1 && isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.saveSubscribedPodcasts(pluginSnapshot.pluginId, scopeBefore, resultPage)
            }
        }
    }

    override suspend fun getRecommendPodcasts(page: Int): Result<PluginCatalogPage<Podcast>> {
        if (!capabilities.supportsRecommendPodcasts) return super.getRecommendPodcasts(page)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getRecommendPodcasts(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                page = page,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun getLibrarySections(): Result<ImmutableList<PluginLibrarySectionSpec>> {
        if (!capabilities.supportsCustomLibrarySections) return Result.success(librarySections)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getLibrarySections(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                fallbackSections = librarySections,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun getLibrarySectionItems(
        section: PluginLibrarySectionSpec,
        page: Int,
    ): Result<PluginCustomSectionPage> {
        if (!capabilities.supportsCustomLibrarySections) return super.getLibrarySectionItems(section, page)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getLibrarySectionItems(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                section = section,
                page = page,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun searchCustomTab(
        tab: PluginCustomSearchTab,
        query: String,
        page: Int,
    ): Result<PluginSearchResult> {
        if (!capabilities.supportsSearch) return super.searchCustomTab(tab, query, page)
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.searchCustomTab(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                tab = tab,
                query = query,
                page = page,
                codeBundle = bundle,
            )
        }
    }

    override suspend fun createPlaylist(request: PluginPlaylistCreateRequest): Result<Playlist> {
        if (!capabilities.supportsPlaylistCreate) return super.createPlaylist(request)
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.createPlaylist(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                request = request,
                capabilities = capabilities,
                codeBundle = bundle,
            )
        }.onSuccess {
            if (isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.invalidateUserPlaylists(pluginSnapshot.pluginId, scopeBefore)
            }
        }
    }

    override suspend fun deletePlaylist(playlist: Playlist): Result<Unit> {
        if (!capabilities.supportsPlaylistDelete) return super.deletePlaylist(playlist)
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.deletePlaylist(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                playlist = playlist,
                codeBundle = bundle,
            )
        }.onSuccess {
            if (isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.invalidateUserPlaylists(pluginSnapshot.pluginId, scopeBefore)
                snapshotCacheStore?.removeRecentCollection(
                    pluginId = pluginSnapshot.pluginId,
                    accountScopeKey = scopeBefore,
                    isPlaylist = true,
                    id = playlist.id,
                )
            }
        }
    }

    override suspend fun addSongsToPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> {
        if (!capabilities.supportsPlaylistEditTracks) return super.addSongsToPlaylist(playlist, songs)
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.addSongsToPlaylist(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                playlist = playlist,
                songs = songs,
                codeBundle = bundle,
            )
        }.onSuccess {
            if (isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.invalidateUserPlaylists(pluginSnapshot.pluginId, scopeBefore)
            }
        }
    }

    override suspend fun removeSongsFromPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> {
        if (!capabilities.supportsPlaylistEditTracks) return super.removeSongsFromPlaylist(playlist, songs)
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.removeSongsFromPlaylist(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                playlist = playlist,
                songs = songs,
                codeBundle = bundle,
            )
        }.onSuccess {
            if (isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.invalidateUserPlaylists(pluginSnapshot.pluginId, scopeBefore)
            }
        }
    }

    override suspend fun renamePlaylist(playlist: Playlist, newTitle: String): Result<Playlist> {
        if (!capabilities.supportsPlaylistRename) return super.renamePlaylist(playlist, newTitle)
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.renamePlaylist(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                playlist = playlist,
                newTitle = newTitle,
                codeBundle = bundle,
            )
        }.onSuccess {
            if (isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.invalidateUserPlaylists(pluginSnapshot.pluginId, scopeBefore)
            }
        }
    }

    override suspend fun reorderPlaylistTracks(
        playlist: Playlist,
        fromIndex: Int,
        toIndex: Int,
    ): Result<Unit> {
        if (!capabilities.supportsPlaylistReorder) {
            return super.reorderPlaylistTracks(playlist, fromIndex, toIndex)
        }
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.reorderPlaylistTracks(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                playlist = playlist,
                fromIndex = fromIndex,
                toIndex = toIndex,
                codeBundle = bundle,
            )
        }.onSuccess {
            if (isScopeStillActive(scopeBefore)) {
                snapshotCacheStore?.invalidateUserPlaylists(pluginSnapshot.pluginId, scopeBefore)
            }
        }
    }

    override suspend fun getAvailableQualities(song: Song): Result<ImmutableList<AudioQualityTier>> = runSuspendCatching {
        val bundle = bundleProvider()
        val primaryTiers = musicFreeAdapter.getAvailableQualities(
            pluginId = pluginSnapshot.pluginId,
            scriptCode = bundle.entryCode,
            userVariables = vars(),
            song = song,
            supportsQualityCatalog = capabilities.supportsQualityCatalog,
            codeBundle = bundle,
        )
        if (song.isPodcastEpisode) {
            return@runSuspendCatching primaryTiers
        }
        val enhancer = resolveAttachedEnhancer(pluginSnapshot.pluginId)
            ?: return@runSuspendCatching primaryTiers
        val enhancerTiers = resolveEnhancerQualitiesForSong(enhancer.info, song, json)
        if (enhancerTiers.isEmpty()) {
            return@runSuspendCatching primaryTiers
        }
        val merged = (primaryTiers + enhancerTiers).toSet()
        AudioQualityTier.CEILING_ORDER.filter { it in merged }.toImmutableList()
    }

    override fun cancelInFlightWork() {
        jsEngine.cancelPluginTasks(pluginSnapshot.pluginId)
    }

    private fun mergeStreamRequestHeaders(
        stream: ResolvedStreamMedia,
        rules: List<PluginRequestHeaderRule>,
    ): ResolvedStreamMedia {
        if (rules.isEmpty()) return stream
        val declarative = PluginRequestHeadersMatcher.resolveHeaders(
            url = stream.uri,
            kind = PluginRequestHeaderKind.AUDIO,
            rules = rules,
            userVariables = vars(),
            storageLookup = { key -> encryptedStorage?.getString(pluginSnapshot.pluginId, key) },
        )
        if (declarative.isEmpty()) return stream
        val merged = PluginRequestHeadersMatcher.mergeHeaders(
            defaults = declarative,
            overrides = stream.headers,
        )
        return stream.copy(headers = merged)
    }

    private fun mergeEnhancedStreamRequestHeaders(
        stream: ResolvedStreamMedia,
        primaryRules: List<PluginRequestHeaderRule>,
        enhancerPluginId: String,
        enhancerRules: List<PluginRequestHeaderRule>,
    ): ResolvedStreamMedia {
        if (primaryRules.isEmpty() && enhancerRules.isEmpty()) return stream
        val primaryDeclarative = if (primaryRules.isNotEmpty()) {
            PluginRequestHeadersMatcher.resolveHeaders(
                url = stream.uri,
                kind = PluginRequestHeaderKind.AUDIO,
                rules = primaryRules,
                userVariables = vars(),
                storageLookup = { key -> encryptedStorage?.getString(pluginSnapshot.pluginId, key) },
            )
        } else {
            emptyMap()
        }
        val enhancerDeclarative = if (enhancerRules.isNotEmpty()) {
            PluginRequestHeadersMatcher.resolveHeaders(
                url = stream.uri,
                kind = PluginRequestHeaderKind.AUDIO,
                rules = enhancerRules,
                userVariables = authCoordinator.getUserVariables(enhancerPluginId),
                storageLookup = { key -> encryptedStorage?.getString(enhancerPluginId, key) },
            )
        } else {
            emptyMap()
        }
        val combinedDeclarative = PluginRequestHeadersMatcher.mergeHeaders(
            defaults = primaryDeclarative,
            overrides = enhancerDeclarative,
        )
        if (combinedDeclarative.isEmpty()) return stream
        val merged = PluginRequestHeadersMatcher.mergeHeaders(
            defaults = combinedDeclarative,
            overrides = stream.headers,
        )
        return stream.copy(headers = merged)
    }

    companion object {
        internal fun resolveEnhancerQualitiesForSong(
            enhancerInfo: PluginLxEnhancerInfo,
            song: Song,
            json: Json,
        ): List<AudioQualityTier> {
            if (enhancerInfo.supportedQualitiesBySource.isEmpty()) return emptyList()
            val payloadObj = song.sourcePayloadJson
                ?.takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() }
            val explicitHint = ((payloadObj?.get("lxSource") as? JsonPrimitive)?.contentOrNull
                ?: (payloadObj?.get("source") as? JsonPrimitive)?.contentOrNull)
                ?.trim()
                ?.lowercase(Locale.ROOT)
            val supported = enhancerInfo.supportedSourceKeys
            if (!explicitHint.isNullOrEmpty() && supported.isNotEmpty() && explicitHint !in supported) {
                return emptyList()
            }
            val sourceKey = if (!explicitHint.isNullOrEmpty() && (supported.isEmpty() || explicitHint in supported)) {
                explicitHint
            } else {
                supported.firstOrNull { it != "local" } ?: supported.firstOrNull() ?: "local"
            }
            return enhancerInfo.supportedQualitiesBySource[sourceKey].orEmpty()
        }
    }
}
