package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.core.automation.plugintest.PluginTestCachedEntity
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionRequest
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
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
import com.amplayer.navidrome.core.pluginruntime.testing.PluginLxActionProbeResult
import com.amplayer.navidrome.core.pluginruntime.testing.PluginRuntimeExportSnapshot
import com.amplayer.navidrome.core.pluginruntime.testing.PluginRuntimeTestBridge
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncPageResult
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginArtistInfo
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginCustomSectionPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPageResult
import com.amplayer.navidrome.core.source.PluginPlaybackContinuationContext
import com.amplayer.navidrome.core.source.PluginPlaybackContinuationResult
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginPlaylistMetadataPatch
import com.amplayer.navidrome.core.source.PluginPlaylistReplaceRequest
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginQrStatus
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginRateLimitSnapshot
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginRecommendTag
import com.amplayer.navidrome.core.source.PluginRecommendTagGroups
import com.amplayer.navidrome.core.source.PluginRemotePlayQueue
import com.amplayer.navidrome.core.source.PluginSavePlayQueueRequest
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.ScrobbleSubmissionTiming
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShareLinkResult
import com.amplayer.navidrome.core.source.PluginShareRecord
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginTopListGroup
import com.amplayer.navidrome.core.source.PluginTrafficPriority
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestHookCatalog
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.pluginTrafficContext
import kotlin.coroutines.coroutineContext
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPluginTestRuntimeSpiTest {

    private val primaryServerId = ServerId("plugin:mf_demo")
    private val lxServerId = ServerId("plugin:lx_enhancer")

    private val primaryPlugin = InstalledPlugin(
        pluginId = "mf_demo",
        serverId = primaryServerId,
        name = "Demo Primary",
        version = "2.1.0",
        kind = PluginKind.PRIMARY,
        enabled = true,
        capabilities = SourceCapabilities.PLUGIN_DEFAULT,
        scrobblePolicy = PluginScrobblePolicy(
            supportsNowPlaying = false,
            submissionTiming = ScrobbleSubmissionTiming.TRACK_END,
            maxBatchSize = 25,
            minListenSeconds = 45,
            minListenRatio = 0.6,
            supportsPodcastProgress = true,
            podcastProgressIntervalSec = 90,
            requiresAuth = true,
        ),
        authSpec = PluginAuthSpec(
            userVariables = persistentListOf(
                PluginUserVariableSpec(key = "apiKey", name = "API Key", secret = true),
            ),
        ),
        authState = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u42", nickname = "Alice")),
        contentSha256 = "sha256_demo_primary",
    )

    private val lxPlugin = InstalledPlugin(
        pluginId = "lx_enhancer",
        serverId = lxServerId,
        name = "Demo LX",
        version = "1.0.0",
        kind = PluginKind.LX_ENHANCER,
        enabled = true,
        lxEnhancerInfo = PluginLxEnhancerInfo(pluginId = "lx_enhancer", name = "Demo LX"),
        contentSha256 = "sha256_demo_lx",
    )

    private class FakeMusicSource(override val serverId: ServerId) : MusicSource {
        override val displayName: String = "Demo Primary"
        override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT
        val observedPriorities = mutableListOf<PluginTrafficPriority?>()
        val scrobbleRequests = mutableListOf<PluginScrobbleRequest>()
        var nextFailure: Throwable? = null
        var receivedSourcePayload: String? = null

        private val sampleSong = Song(
            id = "song_1",
            serverId = serverId,
            title = "Autumn Leaves",
            displayArtist = "Bill Evans",
            sourcePayloadJson = "{\"opaqueToken\":\"host_only_secret_blob\"}",
        )
        private val sampleAlbum = Album(id = "alb_1", serverId = serverId, title = "Portrait in Jazz", displayArtist = "Bill Evans")
        private val sampleArtist = Artist(id = "art_1", serverId = serverId, name = "Bill Evans")
        private val samplePlaylist = Playlist(id = "pl_1", serverId = serverId, name = "Jazz Favorites")
        private val samplePodcast = Podcast(id = "pod_1", title = "Jazz Radio", serverId = serverId)

        private suspend fun recordContext() {
            observedPriorities += coroutineContext.pluginTrafficContext()?.priority
            nextFailure?.let { throw it }
        }

        override suspend fun search(query: String, type: PluginSearchType, page: Int): Result<PluginSearchResult> {
            recordContext()
            return Result.success(PluginSearchResult(query = query, type = type, page = page, songs = persistentListOf(sampleSong)))
        }
        override suspend fun getSearchSuggestions(query: String): Result<ImmutableList<String>> { recordContext(); return Result.success(persistentListOf("jazz")) }
        override suspend fun getRecommendSheetTags(): Result<PluginRecommendTagGroups> { recordContext(); return Result.success(PluginRecommendTagGroups(pinned = persistentListOf(PluginRecommendTag("t1", "Jazz")))) }
        override suspend fun getRecommendSheetsByTag(tag: PluginRecommendTag?, page: Int): Result<PluginCatalogPage<Playlist>> { recordContext(); return Result.success(PluginCatalogPage(persistentListOf(samplePlaylist))) }
        override suspend fun getTopLists(): Result<ImmutableList<PluginTopListGroup>> { recordContext(); return Result.success(persistentListOf(PluginTopListGroup("Charts", persistentListOf(samplePlaylist)))) }
        override suspend fun getTopListDetail(topList: Playlist, page: Int): Result<PluginPlaylistDetail> { recordContext(); return Result.success(PluginPlaylistDetail(topList, PluginCatalogPage(persistentListOf(sampleSong)))) }
        override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> { recordContext(); return Result.success(PluginAlbumDetail(album, PluginCatalogPage(persistentListOf(sampleSong)))) }
        override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> { recordContext(); return Result.success(PluginPlaylistDetail(playlist, PluginCatalogPage(persistentListOf(sampleSong)))) }
        override suspend fun getArtistWorks(artist: Artist, type: PluginSearchType, page: Int): Result<PluginSearchResult> { recordContext(); return Result.success(PluginSearchResult(artist.name, type, songs = persistentListOf(sampleSong))) }
        override suspend fun getArtistInfo(artist: Artist): Result<PluginArtistInfo?> { recordContext(); return Result.success(PluginArtistInfo(biography = "Bio", similarArtists = persistentListOf(sampleArtist))) }
        override suspend fun importMusicSheet(urlLike: String): Result<PlaylistWithSongs> { recordContext(); return Result.success(PlaylistWithSongs(samplePlaylist, persistentListOf(sampleSong))) }
        override suspend fun importMusicItem(urlLike: String): Result<Song> { recordContext(); return Result.success(sampleSong) }
        override suspend fun getShareLink(targetType: PluginShareTargetType, targetId: String, targetPayloadJson: String?): Result<PluginShareLinkResult?> {
            recordContext()
            return Result.success(PluginShareLinkResult("https://music.example.com/track/$targetId?token=super_secret_q"))
        }
        override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, forceRefresh: Boolean): ResolvedStreamMedia {
            recordContext()
            receivedSourcePayload = song.sourcePayloadJson
            return ResolvedStreamMedia(
                uri = "https://cdn.example.com/audio.flac?token=secret_stream_token_999",
                headers = mapOf("Cookie" to "sid=raw_cookie_secret"),
                actualQuality = qualityTier,
            )
        }
        override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics {
            recordContext()
            receivedSourcePayload = song.sourcePayloadJson
            return PluginRawLyrics(rawLrc = "[00:01.00]Falling leaves")
        }
        override suspend fun getAvailableQualities(song: Song): Result<ImmutableList<AudioQualityTier>> { recordContext(); return Result.success(persistentListOf(AudioQualityTier.HIGH, AudioQualityTier.LOSSLESS)) }
        override suspend fun getPodcastDetail(podcast: Podcast, page: Int, sortOrder: PodcastEpisodeSortOrder): Result<PluginPodcastDetail> { recordContext(); return Result.success(PluginPodcastDetail(podcast, persistentListOf(sampleSong))) }
        override suspend fun getPodcastEpisodes(podcast: Podcast, page: Int, sortOrder: PodcastEpisodeSortOrder): Result<PluginPageResult<Song>> { recordContext(); return Result.success(PluginCatalogPage(persistentListOf(sampleSong))) }
        override suspend fun getUserSubscribedPodcasts(page: Int): Result<PluginPageResult<Podcast>> { recordContext(); return Result.success(PluginCatalogPage(persistentListOf(samplePodcast))) }
        override suspend fun getRecommendPodcasts(page: Int): Result<PluginPageResult<Podcast>> { recordContext(); return Result.success(PluginCatalogPage(persistentListOf(samplePodcast))) }
        override suspend fun getLibrarySections(): Result<ImmutableList<PluginLibrarySectionSpec>> { recordContext(); return Result.success(persistentListOf(PluginLibrarySectionSpec("sec_1", "Saved"))) }
        override suspend fun getLibrarySectionItems(section: PluginLibrarySectionSpec, page: Int): Result<PluginCustomSectionPage> { recordContext(); return Result.success(PluginCustomSectionPage(songs = persistentListOf(sampleSong))) }
        override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> {
            recordContext()
            return Result.success(PluginHomeShelfFeed(sections = persistentListOf(PluginHomeShelfSection("h1", "Top", persistentListOf(PluginShelfItem.SongItem(sampleSong))))))
        }
        override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> { recordContext(); return Result.success(PluginUserPlaylistsPage(created = persistentListOf(samplePlaylist))) }
        override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> { recordContext(); return Result.success(PluginCatalogPage(persistentListOf(sampleSong))) }
        override suspend fun getUserLikedSongIds(): Result<ImmutableSet<String>> { recordContext(); return Result.success(persistentSetOf("song_1")) }
        override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> { recordContext(); return Result.success(PluginCatalogPage(persistentListOf(sampleAlbum))) }
        override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> { recordContext(); return Result.success(PluginCatalogPage(persistentListOf(sampleArtist))) }
        override suspend fun getUserRecentSongs(limit: Int): Result<ImmutableList<Song>> { recordContext(); return Result.success(persistentListOf(sampleSong)) }
        override suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> { recordContext(); return Result.success(PluginDailyRecommendSongs(persistentListOf(sampleSong))) }
        override suspend fun getDailyRecommendPlaylists(): Result<ImmutableList<Playlist>> { recordContext(); return Result.success(persistentListOf(samplePlaylist)) }
        override suspend fun getPersonalFm(): Result<ImmutableList<Song>> { recordContext(); return Result.success(persistentListOf(sampleSong)) }
        override suspend fun getPlayQueue(): Result<PluginRemotePlayQueue?> { recordContext(); return Result.success(PluginRemotePlayQueue(entries = persistentListOf(sampleSong))) }
        override suspend fun checkCollectionSaved(type: PluginCollectionType, targetId: String): Result<Boolean> { recordContext(); return Result.success(true) }
        override suspend fun setSongLiked(song: Song, liked: Boolean): Result<Boolean> { recordContext(); return Result.success(true) }
        override suspend fun setSongRating(song: Song, rating: Int): Result<Boolean> { recordContext(); return Result.success(true) }
        override suspend fun savePlayQueue(request: PluginSavePlayQueueRequest): Result<Boolean> { recordContext(); return Result.success(true) }
        override suspend fun setCollectionSaved(type: PluginCollectionType, targetId: String, saved: Boolean): Result<Boolean> { recordContext(); return Result.success(true) }
        override suspend fun createPlaylist(request: PluginPlaylistCreateRequest): Result<Playlist> { recordContext(); return Result.success(samplePlaylist) }
        override suspend fun deletePlaylist(playlist: Playlist): Result<Unit> { recordContext(); return Result.success(Unit) }
        override suspend fun addSongsToPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> { recordContext(); return Result.success(Unit) }
        override suspend fun removeSongsFromPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> { recordContext(); return Result.success(Unit) }
        override suspend fun renamePlaylist(playlist: Playlist, newTitle: String): Result<Playlist> { recordContext(); return Result.success(samplePlaylist.copy(name = newTitle)) }
        override suspend fun reorderPlaylistTracks(playlist: Playlist, fromIndex: Int, toIndex: Int): Result<Unit> { recordContext(); return Result.success(Unit) }
        override suspend fun resolveCoverArtCandidates(coverArtId: String, sizePx: Int?): Result<List<ResolvedArtworkMedia>> {
            recordContext()
            return Result.success(listOf(ResolvedArtworkMedia("https://cdn.example.com/art/$coverArtId.jpg")))
        }
        override suspend fun scrobble(request: PluginScrobbleRequest): Result<Boolean> {
            recordContext()
            scrobbleRequests += request
            return Result.success(true)
        }
        override suspend fun getSimilarSongs(song: Song, count: Int): Result<ImmutableList<Song>> { recordContext(); return Result.success(persistentListOf(sampleSong)) }
        override suspend fun getPlaybackContinuation(song: Song, context: PluginPlaybackContinuationContext): Result<PluginPlaybackContinuationResult> {
            recordContext()
            return Result.success(PluginPlaybackContinuationResult(songs = persistentListOf(sampleSong)))
        }
        override suspend fun getRandomSongs(request: PluginRandomSongsRequest): Result<ImmutableList<Song>> { recordContext(); return Result.success(persistentListOf(sampleSong)) }
        override suspend fun updatePlaylistMetadata(playlist: Playlist, patch: PluginPlaylistMetadataPatch): Result<Playlist> { recordContext(); return Result.success(playlist.copy(name = patch.title ?: playlist.name)) }
        override suspend fun replacePlaylistTracks(playlist: Playlist, songs: List<Song>, request: PluginPlaylistReplaceRequest): Result<PlaylistWithSongs> { recordContext(); return Result.success(PlaylistWithSongs(playlist, persistentListOf(sampleSong))) }
        override suspend fun listShares(): Result<ImmutableList<PluginShareRecord>> { recordContext(); return Result.success(persistentListOf(PluginShareRecord("sh_1", "https://share.example.com/sh_1"))) }
        override suspend fun deleteShare(shareId: String): Result<Boolean> { recordContext(); return Result.success(true) }
        override suspend fun getMusicFolders(): Result<ImmutableList<MusicFolder>> { recordContext(); return Result.success(persistentListOf(MusicFolder("f_1", serverId, "Main"))) }
        override suspend fun getGenres(): Result<ImmutableList<Genre>> { recordContext(); return Result.success(persistentListOf(Genre("Jazz", serverId, 10, 2))) }
        override suspend fun syncCatalogPage(request: CatalogSyncPageRequest): Result<CatalogSyncPageResult> { recordContext(); return Result.success(CatalogSyncPageResult(scope = request.scope, songs = persistentListOf(sampleSong))) }
    }

    private fun buildSpi(
        source: FakeMusicSource,
        exportedHooks: Set<String> = PluginTestHookCatalog.PRIMARY_HOOKS.map { it.hookName }.toSet(),
        logs: List<PluginDiagnosticLogEntry> = emptyList(),
        preAuthController: AdbPreAuthSessionController? = null,
    ): AppPluginTestRuntimeSpi {
        val pluginManager = object : PluginManager {
            override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> =
                MutableStateFlow(persistentListOf(primaryPlugin, lxPlugin))
            override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> = error("unused")
            override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> = error("unused")
            override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> = error("unused")
            override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> = error("unused")
            override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = Result.success(Unit)
            override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = Result.success(Unit)
            override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = Result.success(Unit)
            override suspend fun getUserVariables(pluginId: String): Map<String, String> = mapOf("apiKey" to "raw_secret_api_key_value")
            override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> = Result.success(PluginAuthState())
            override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> = Result.success(PluginQrSession("qr_key_1", "https://qr.example.com/1", 120))
            override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> = Result.success(PluginQrPollResult(PluginQrStatus.WAITING))
            override suspend fun submitWebAuthCookies(pluginId: String, cookiesByDomain: Map<String, Map<String, String>>, rawCookieHeader: String?): Result<PluginAuthState> = Result.success(PluginAuthState())
            override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> = Result.success(primaryPlugin.authState)
            override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = Result.success(PluginAuthState(loggedIn = false))
            override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> = emptyList()
            override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = Result.success(0)
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }
        val sourceRegistry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf(source))
            override fun getSource(serverId: ServerId): MusicSource? = if (serverId == primaryServerId) source else null
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }
        val drmResolver = object : PluginDrmLicenseResolver {
            override suspend fun acquireDrmLicense(serverId: ServerId, request: PluginDrmLicenseRequest): Result<ByteArray> =
                Result.success(byteArrayOf(1, 2, 3, 4))
        }
        val rateLimitInspector = object : PluginRateLimitInspector {
            override fun isCoolingDown(pluginId: String, endpointKey: String?): Boolean = false
            override fun rateLimitSnapshot(pluginId: String, endpointKey: String?): PluginRateLimitSnapshot =
                PluginRateLimitSnapshot(pluginId, false, 0L, false)
        }
        val logger = object : PluginDiagnosticLogger {
            override fun log(level: PluginLogLevel, category: PluginLogCategory, pluginId: String?, event: String, message: String, detail: String?) = Unit
            override fun snapshot(pluginId: String?, limit: Int): List<PluginDiagnosticLogEntry> =
                logs.filter { pluginId == null || it.pluginId == pluginId }.take(limit)
            override fun entryCount(pluginId: String?): Int = logs.size
            override fun clear(pluginId: String?) = Unit
        }
        val bridge = object : PluginRuntimeTestBridge {
            override suspend fun inspectInstalledExports(plugin: InstalledPlugin): PluginRuntimeExportSnapshot =
                if (plugin.kind == PluginKind.PRIMARY) {
                    PluginRuntimeExportSnapshot(exportedHooks = exportedHooks, hostVersion = "2.0.51", cacheEntryCount = 3)
                } else {
                    PluginRuntimeExportSnapshot(lxEnhancerActions = setOf("lx.musicUrl", "lx.lyric"), hostVersion = "2.0.51")
                }

            override suspend fun executeLxAction(
                enhancer: InstalledPlugin,
                action: String,
                song: Song,
                qualityTier: AudioQualityTier,
                sourceKeyOverride: String?,
            ): PluginLxActionProbeResult = when (action) {
                "lx.musicUrl" -> PluginLxActionProbeResult(
                    ok = true,
                    resolvedStream = ResolvedStreamMedia(uri = "https://lx.example.com/s.flac?token=lx_secret_tok", actualQuality = qualityTier),
                )
                "lx.lyric" -> PluginLxActionProbeResult(ok = true, rawLyrics = PluginRawLyrics(rawLrc = "[00:00.00]LX Lyric"))
                else -> PluginLxActionProbeResult(ok = false, errorCode = "UNSUPPORTED")
            }

            override suspend fun userVariablePresence(plugin: InstalledPlugin): Map<String, Boolean> = mapOf("apiKey" to true)
        }
        return AppPluginTestRuntimeSpi(
            pluginManager = pluginManager,
            sourceRegistry = sourceRegistry,
            streamUrlResolver = null,
            lyricsResolver = null,
            drmLicenseResolver = drmResolver,
            rateLimitInspector = rateLimitInspector,
            diagnosticLogger = logger,
            runtimeBridge = bridge,
            clock = MonotonicClock { 1_000L },
            preAuthController = preAuthController,
        )
    }

    @Test
    fun `inspectPlugin reports real exported hooks scrobblePolicy autoUpdatePreAuthorized and userVariable presence without leaking plaintext secrets`() = runTest {
        val tempDir = java.nio.file.Files.createTempDirectory("inspect_preauth_test").toFile()
        try {
            val clock = MonotonicClock { 1_000L }
            val sessionManager = AdbAutomationSessionManager(clock)
            sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_INSTALL, AdbAutomationScope.PLUGIN_TEST_READ))
            val lifecycleGuard = AutomationLifecycleGuard(sessionManager, clock)
            val preAuthStore = AdbPreAuthStore(
                storageFile = java.io.File(tempDir, AdbPreAuthStore.FILE_NAME),
                wallClockMs = { 5_000L },
            )
            preAuthStore.setAllowedScopes(setOf(AdbAutomationScope.PLUGIN_INSTALL))
            preAuthStore.setEnabled(true)
            val preAuthController = AdbPreAuthSessionController.createForTesting(
                preAuthStore = preAuthStore,
                sessionManager = sessionManager,
                lifecycleGuard = lifecycleGuard,
                wallClockMs = { 5_000L },
            )

            val source = FakeMusicSource(primaryServerId)
            val spi = buildSpi(
                source = source,
                exportedHooks = setOf("search", "getMediaSource", "qrAuth.createQr"),
                preAuthController = preAuthController,
            )

            val plugins = spi.listInstalledPlugins()
            assertEquals(2, plugins.size)
            val inspectedBefore = spi.inspectPlugin("mf_demo")
            assertNotNull(inspectedBefore)
            assertEquals(setOf("search", "getMediaSource", "qrAuth.createQr"), inspectedBefore!!.exportedHooks)
            assertEquals(mapOf("apiKey" to true), inspectedBefore.userVariablePresence)
            assertEquals(3, inspectedBefore.cacheEntryCount)
            assertFalse(inspectedBefore.autoUpdatePreAuthorized)
            assertEquals(PluginScrobblePolicy.DEFAULT, inspectedBefore.scrobblePolicy)
            assertFalse(inspectedBefore.toString().contains("raw_secret_api_key_value"))

            // Live source without custom policy falls back to default, while plugin-only policy works when source is absent;
            // pre-authorizing mf_demo flips autoUpdatePreAuthorized to true.
            preAuthController.addPreAuthorizedPluginId("mf_demo")
            val inspectedAfter = spi.inspectPlugin("mf_demo")!!
            assertTrue(inspectedAfter.autoUpdatePreAuthorized)

            // Verify custom scrobblePolicy from InstalledPlugin surfaces when no live source overrides it.
            val spiWithoutLiveSource = AppPluginTestRuntimeSpi(
                pluginManager = object : PluginManager {
                    override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> =
                        MutableStateFlow(persistentListOf(primaryPlugin))
                    override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> = error("unused")
                    override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> = error("unused")
                    override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> = error("unused")
                    override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> = error("unused")
                    override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = Result.success(Unit)
                    override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = Result.success(Unit)
                    override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = Result.success(Unit)
                    override suspend fun getUserVariables(pluginId: String): Map<String, String> = emptyMap()
                    override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> = Result.success(PluginAuthState())
                    override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> = error("unused")
                    override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> = error("unused")
                    override suspend fun submitWebAuthCookies(pluginId: String, cookiesByDomain: Map<String, Map<String, String>>, rawCookieHeader: String?): Result<PluginAuthState> = Result.success(PluginAuthState())
                    override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> = Result.success(primaryPlugin.authState)
                    override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = Result.success(PluginAuthState(loggedIn = false))
                    override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> = emptyList()
                    override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = Result.success(0)
                    override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
                },
                sourceRegistry = null,
                streamUrlResolver = null,
                lyricsResolver = null,
                drmLicenseResolver = null,
                rateLimitInspector = com.amplayer.navidrome.core.source.NoOpPluginRateLimitInspector,
                diagnosticLogger = com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger,
                runtimeBridge = null,
                clock = clock,
                preAuthController = preAuthController,
            )
            val customPolicyInspected = spiWithoutLiveSource.inspectPlugin("mf_demo")!!
            assertEquals(ScrobbleSubmissionTiming.TRACK_END, customPolicyInspected.scrobblePolicy.submissionTiming)
            assertFalse(customPolicyInspected.scrobblePolicy.supportsNowPlaying)
            assertEquals(45, customPolicyInspected.scrobblePolicy.minListenSeconds)
            assertEquals(25, customPolicyInspected.scrobblePolicy.maxBatchSize)
            assertTrue(customPolicyInspected.autoUpdatePreAuthorized)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `executes all 62 primary hooks and both LX enhancer actions under LOW traffic priority with zero secret leakage`() = runTest {
        val source = FakeMusicSource(primaryServerId)
        val spi = buildSpi(source)

        val cachedSong = PluginTestCachedEntity(
            refId = "ref_1", kind = PluginTestEntityKind.SONG, pluginId = "mf_demo",
            serverId = primaryServerId.value, accountRef = "u42", entityId = "song_1",
            title = "Autumn Leaves", subtitle = "Bill Evans",
            sourcePayloadJson = "{\"opaqueToken\":\"host_only_secret_blob\"}",
        )
        val cachedPlaylist = PluginTestCachedEntity(
            refId = "ref_2", kind = PluginTestEntityKind.PLAYLIST, pluginId = "mf_demo",
            serverId = primaryServerId.value, accountRef = "u42", entityId = "pl_1", title = "Jazz",
        )

        val hookSeedParams = mapOf(
            "id" to "item_1",
            "songId" to "song_1",
            "albumId" to "alb_1",
            "artistId" to "art_1",
            "playlistId" to "pl_1",
            "podcastId" to "pod_1",
            "sectionId" to "sec_1",
            "targetId" to "pl_1",
            "urlLike" to "https://music.example.com/sheet/1",
            "challenge" to "AQIDBA==",
            "key" to "qr_key_1",
            "title" to "New Test Sheet",
            "newTitle" to "Renamed Sheet",
            "fromIndex" to "0",
            "toIndex" to "1",
            "coverArtId" to "al-100",
            "shareId" to "sh_1",
        )

        assertEquals(64, PluginTestHookCatalog.PRIMARY_HOOKS.size)
        for (descriptor in PluginTestHookCatalog.PRIMARY_HOOKS) {
            val isPlaylistTrackEdit = descriptor.hookName == "addSongsToPlaylist" ||
                descriptor.hookName == "removeSongsFromPlaylist" ||
                descriptor.hookName == "replacePlaylistTracks"
            val outcome = spi.executeHook(
                PluginTestHookExecutionRequest(
                    requestId = "req_${descriptor.hookName}",
                    runId = "ptf_all",
                    stepId = "step_${descriptor.hookName}",
                    pluginId = "mf_demo",
                    serverId = primaryServerId.value,
                    accountRef = "u42",
                    hookName = descriptor.hookName,
                    layer = PluginTestLayer.RUNTIME,
                    params = hookSeedParams,
                    resolvedEntity = if (isPlaylistTrackEdit) cachedPlaylist else cachedSong,
                    secondaryEntity = if (isPlaylistTrackEdit) cachedSong else null,
                ),
            )
            assertTrue("Expected hook '${descriptor.hookName}' to succeed but got: ${outcome.actual}", outcome.ok)
            assertFalse("Stream/share token leaked in '${descriptor.hookName}': ${outcome.actual}", outcome.actual.orEmpty().contains("secret_stream_token_999"))
            assertFalse("Cookie leaked in '${descriptor.hookName}': ${outcome.actual}", outcome.actual.orEmpty().contains("raw_cookie_secret"))
            assertFalse("Opaque payload leaked in '${descriptor.hookName}': ${outcome.actual}", outcome.actual.orEmpty().contains("host_only_secret_blob"))
        }
        assertEquals("{\"opaqueToken\":\"host_only_secret_blob\"}", source.receivedSourcePayload)
        assertTrue(source.observedPriorities.isNotEmpty())
        assertTrue(source.observedPriorities.all { it == PluginTrafficPriority.LOW })

        // Verify both LX enhancer actions.
        val lxUrl = spi.executeHook(
            PluginTestHookExecutionRequest("req_lx1", "ptf_lx", "s1", "lx_enhancer", lxServerId.value, null, "lx.musicUrl", PluginTestLayer.RUNTIME, resolvedEntity = cachedSong),
        )
        assertTrue(lxUrl.ok)
        assertFalse(lxUrl.actual.orEmpty().contains("lx_secret_tok"))

        val lxLyric = spi.executeHook(
            PluginTestHookExecutionRequest("req_lx2", "ptf_lx", "s2", "lx_enhancer", lxServerId.value, null, "lx.lyric", PluginTestLayer.RUNTIME, resolvedEntity = cachedSong),
        )
        assertTrue(lxLyric.ok)
        assertNotNull(lxLyric.lyricProbe)
    }

    @Test
    fun `propagates RATE_LIMITED VERIFICATION_REQUIRED AUTH_EXPIRED and redacts queried logs`() = runTest {
        val source = FakeMusicSource(primaryServerId)
        val spi = buildSpi(
            source = source,
            logs = listOf(
                PluginDiagnosticLogEntry(
                    timestampEpochMs = 5_000L,
                    level = PluginLogLevel.ERROR,
                    category = PluginLogCategory.HTTP,
                    pluginId = "mf_demo",
                    event = "http_fail",
                    message = "Cookie: sid=raw_log_cookie_abc",
                    detail = "Authorization: Bearer raw_log_bearer_xyz",
                ),
            ),
        )

        source.nextFailure = PluginSourceException(PluginErrorCode.RATE_LIMITED, "429", httpStatus = 429, retryAfterMs = 15_000L)
        val rateLimited = spi.executeHook(PluginTestHookExecutionRequest("r1", "run1", "s1", "mf_demo", primaryServerId.value, "u42", "search", PluginTestLayer.RUNTIME))
        assertFalse(rateLimited.ok)
        assertEquals(PluginErrorCode.RATE_LIMITED.name, rateLimited.businessErrorCode)
        assertEquals(429, rateLimited.httpStatus)
        assertEquals(15_000L, rateLimited.retryAfterMs)
        assertEquals(PluginTestRootCauseCategory.RATE_LIMITED, rateLimited.rootCauseCategory)

        source.nextFailure = PluginSourceException(PluginErrorCode.VERIFICATION_REQUIRED, "captcha", httpStatus = 403)
        val verify = spi.executeHook(PluginTestHookExecutionRequest("r2", "run1", "s2", "mf_demo", primaryServerId.value, "u42", "search", PluginTestLayer.RUNTIME))
        assertEquals(PluginErrorCode.VERIFICATION_REQUIRED.name, verify.businessErrorCode)
        assertEquals(PluginTestRootCauseCategory.AUTH_EXPIRED_OR_MISSING, verify.rootCauseCategory)

        source.nextFailure = PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "expired", httpStatus = 401)
        val authExp = spi.executeHook(PluginTestHookExecutionRequest("r3", "run1", "s3", "mf_demo", primaryServerId.value, "u42", "search", PluginTestLayer.RUNTIME))
        assertEquals(PluginErrorCode.AUTH_EXPIRED.name, authExp.businessErrorCode)
        assertEquals(PluginTestRootCauseCategory.AUTH_EXPIRED_OR_MISSING, authExp.rootCauseCategory)

        val logs = spi.queryRedactedLogs(pluginId = "mf_demo", startEpochMs = 4_000L, endEpochMs = 6_000L, limit = 10)
        assertEquals(1, logs.size)
        assertFalse(logs.single().message.contains("raw_log_cookie_abc"))
        assertFalse(logs.single().detail.orEmpty().contains("raw_log_bearer_xyz"))
    }

    @Test
    fun `chains search to getMediaSource and getLyric through PluginTestRunner using opaque refs without leaking payloads`() = runTest {
        val source = FakeMusicSource(primaryServerId)
        val spi = buildSpi(source)
        val clock = MonotonicClock { 5_000L }
        val sessionManager = com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(com.amplayer.navidrome.core.automation.session.AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)
        val caseRegistry = com.amplayer.navidrome.core.automation.plugintest.PluginTestCaseRegistry.createForTesting(
            setOf(
                com.amplayer.navidrome.core.automation.plugintest.BuiltInPluginContractTestContributor(),
                com.amplayer.navidrome.core.automation.plugintest.BuiltInPluginRuntimeTestContributor(),
                com.amplayer.navidrome.core.automation.plugintest.BuiltInPluginIntegrationTestContributor(),
            ),
        )
        val refCache = com.amplayer.navidrome.core.automation.plugintest.PluginTestEntityRefCache.createForTesting(clock, sessionManager)
        val runner = com.amplayer.navidrome.core.automation.plugintest.PluginTestRunner.createForTesting(
            sessionManager = sessionManager,
            caseRegistry = caseRegistry,
            entityRefCache = refCache,
            clock = clock,
            runtimeSpi = spi,
        )
        val dispatcher = com.amplayer.navidrome.core.automation.plugintest.PluginTestToolDispatcher.createForTesting(
            sessionManager = sessionManager,
            caseRegistry = caseRegistry,
            runner = runner,
            runtimeSpi = spi,
        )
        val plan = com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestPlan(
            planId = "app_full_chain",
            pluginId = "mf_demo",
            steps = listOf(
                com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestStep(
                    stepId = "s1_search",
                    caseId = "runtime.hook.search",
                    params = mapOf("query" to "Autumn"),
                    outputRefAlias = "track",
                ),
                com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestStep(
                    stepId = "s2_media",
                    caseId = "runtime.hook.getMediaSource",
                    inputRefBindings = mapOf("entityRef" to "track"),
                ),
                com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestStep(
                    stepId = "s3_lyric",
                    caseId = "runtime.hook.getLyric",
                    inputRefBindings = mapOf("entityRef" to "track"),
                ),
            ),
        )
        val planJson = com.amplayer.navidrome.core.automation.protocol.AutomationJson.encodeToString(
            com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestPlan.serializer(),
            plan,
        )
        val result = dispatcher.invoke(
            com.amplayer.navidrome.core.automation.registry.AutomationToolRequest(
                requestId = "req-app-chain",
                toolId = com.amplayer.navidrome.core.automation.plugintest.PluginTestToolNames.PLUGIN_TEST_RUN,
                arguments = mapOf("planJson" to planJson),
            ),
        )
        assertTrue("Expected chained run to succeed: ${result.payloadJson}", result.ok)
        assertEquals("{\"opaqueToken\":\"host_only_secret_blob\"}", source.receivedSourcePayload)
        assertFalse(result.payloadJson.contains("host_only_secret_blob"))
        assertFalse(result.payloadJson.contains("secret_stream_token_999"))
        assertFalse(result.payloadJson.contains("raw_cookie_secret"))
    }

    @Test
    fun `scrobble hook supports full flat params and itemsJson batch with cached refs and queryRedactedLogs returns newest window`() = runTest {
        val source = FakeMusicSource(primaryServerId)
        val manyLogs = (1..15).map { idx ->
            PluginDiagnosticLogEntry(
                timestampEpochMs = 1_000L + idx * 100L,
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.PLAYBACK,
                pluginId = "mf_demo",
                event = "scrobble_delivered_ok",
                message = "items=$idx",
                seq = idx.toLong(),
            )
        }
        val spi = buildSpi(source, logs = manyLogs)

        // queryRedactedLogs returns the newest `limit` entries rather than oldest.
        val newest5 = spi.queryRedactedLogs(pluginId = "mf_demo", limit = 5)
        assertEquals(listOf(11L, 12L, 13L, 14L, 15L), newest5.map { it.seq })

        val cachedSong1 = PluginTestCachedEntity(
            refId = "ref_1", kind = PluginTestEntityKind.SONG, pluginId = "mf_demo",
            serverId = primaryServerId.value, accountRef = "u42", entityId = "song_1",
            title = "Track One", subtitle = "Artist One",
            sourcePayloadJson = """{"opaque":"payload_1"}""",
        )
        val cachedSong2 = PluginTestCachedEntity(
            refId = "ref_2", kind = PluginTestEntityKind.SONG, pluginId = "mf_demo",
            serverId = primaryServerId.value, accountRef = "u42", entityId = "song_2",
            title = "Track Two", subtitle = "Artist Two",
            sourcePayloadJson = """{"opaque":"payload_2"}""",
        )

        // Batch itemsJson submission resolves per-item entityRefs preserving host-only sourcePayloadJson.
        val batchOutcome = spi.executeHook(
            PluginTestHookExecutionRequest(
                requestId = "req-scrobble-batch",
                runId = "run-1",
                stepId = "s1",
                pluginId = "mf_demo",
                serverId = primaryServerId.value,
                accountRef = "u42",
                hookName = "scrobble",
                layer = PluginTestLayer.RUNTIME,
                params = mapOf(
                    "submission" to "true",
                    "itemsJson" to """[
                        {"entityRef":"ref_1","playedAtEpochMs":1700000000000,"playedDurationMs":95000,"endReason":"completed","eventType":"ended","sourceContext":{"type":"album","sourceId":"alb_9","title":"Album 9"}},
                        {"entityRef":"ref_2","playedAtEpochMs":1700000100000,"playedDurationMs":60000,"endReason":"skipped","eventType":"ended","sourceType":"playlist","sourceId":"pl_3","isOfflinePlayback":true}
                    ]""",
                ),
                resolvedEntitiesByRef = mapOf("ref_1" to cachedSong1, "ref_2" to cachedSong2),
            ),
        )
        assertTrue("Expected batch scrobble ok: ${batchOutcome.actual}", batchOutcome.ok)
        assertEquals(2, batchOutcome.entityCount)
        val sentBatch = source.scrobbleRequests.last()
        assertTrue(sentBatch.submission)
        assertEquals(2, sentBatch.items.size)
        assertEquals("""{"opaque":"payload_1"}""", sentBatch.items[0].song.sourcePayloadJson)
        assertEquals("alb_9", sentBatch.items[0].sourceContext?.sourceId)
        assertEquals("""{"opaque":"payload_2"}""", sentBatch.items[1].song.sourcePayloadJson)
        assertEquals(true, sentBatch.items[1].isOfflinePlayback)

        // Sensitive key inside itemsJson must be rejected.
        val sensitiveBatch = spi.executeHook(
            PluginTestHookExecutionRequest(
                requestId = "req-scrobble-bad",
                runId = "run-1",
                stepId = "s2",
                pluginId = "mf_demo",
                serverId = primaryServerId.value,
                accountRef = "u42",
                hookName = "scrobble",
                layer = PluginTestLayer.RUNTIME,
                params = mapOf(
                    "itemsJson" to """[{"songId":"song_1","sourcePayloadJson":"{\"secret\":1}"}]""",
                ),
            ),
        )
        assertFalse(sensitiveBatch.ok)
        assertEquals("seed_validation", sensitiveBatch.failedStage)
    }
}
