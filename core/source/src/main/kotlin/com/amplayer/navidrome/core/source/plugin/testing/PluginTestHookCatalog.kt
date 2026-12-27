package com.amplayer.navidrome.core.source.plugin.testing

import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginKind
import java.util.Locale

/**
 * Pure-JVM canonical catalog covering all 64 primary plugin hooks (62 top-level hooks plus
 * `qrAuth.createQr` and `qrAuth.pollQr`) and both LX Music v2.0+ enhancer actions (`lx.musicUrl`
 * and `lx.lyric`), together with export-based capability availability and root-cause classifiers.
 */
object PluginTestHookCatalog {

    const val SCOPE_PLUGIN_TEST_READ: String = "plugin_test_read"
    const val SCOPE_PLUGIN_TEST_PLAYBACK: String = "plugin_test_playback"
    const val SCOPE_PLAYLIST_WRITE: String = "playlist_write"

    const val LX_ACTION_MUSIC_URL: String = "lx.musicUrl"
    const val LX_ACTION_LYRIC: String = "lx.lyric"

    val PRIMARY_HOOKS: List<PluginTestHookDescriptor> = listOf(
        // Search, suggestions & discovery (6)
        hook("search", "search", suites = listOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.SEARCH, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL), desc = "Search catalog entities across supported search types"),
        hook("getSearchSuggestions", "search", suites = listOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.FULL), desc = "Fetch keyword autocomplete suggestions"),
        hook("getRecommendSheetTags", "discovery", suites = listOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.SEARCH, PluginTestSuiteId.FULL), desc = "Fetch curated playlist tag groups"),
        hook("getRecommendSheetsByTag", "discovery", requiresSeedData = true, suites = listOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.FULL), desc = "List recommended playlists for a tag"),
        hook("getTopLists", "discovery", suites = listOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.SEARCH, PluginTestSuiteId.FULL), desc = "Fetch top chart groups"),
        hook("getTopListDetail", "discovery", requiresSeedData = true, suites = listOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.FULL), desc = "Fetch tracks inside a chart entry"),
        // Catalog details, import & share (9)
        hook("getAlbumInfo", "catalog", requiresSeedData = true, suites = listOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL), desc = "Fetch album metadata and tracks"),
        hook("getMusicSheetInfo", "catalog", requiresSeedData = true, suites = listOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Fetch playlist metadata and tracks"),
        hook("getArtistWorks", "catalog", requiresSeedData = true, suites = listOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL), desc = "Paginate artist songs and albums"),
        hook("getArtistInfo", "catalog", requiresSeedData = true, suites = listOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.FULL), desc = "Fetch artist biography, portrait, hero images, and similar artists"),
        hook("getArtistSections", "catalog", requiresSeedData = true, suites = listOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.COMPATIBILITY, PluginTestSuiteId.FULL), desc = "Fetch declarative artist page sections and curated highlights"),
        hook("getArtistSectionItems", "catalog", requiresSeedData = true, suites = listOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.FULL), desc = "Paginate items inside a declarative artist page section"),
        hook("importMusicSheet", "import", requiresSeedData = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Import playlist from share URL or identifier"),
        hook("importMusicItem", "import", requiresSeedData = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Import single track from share URL or identifier"),
        hook("getShareLink", "share", requiresSeedData = true, aliases = listOf("getShareUrl"), suites = listOf(PluginTestSuiteId.COMPATIBILITY, PluginTestSuiteId.FULL), desc = "Resolve external HTTP(S) share link"),
        // Playback, DRM & lyrics (4)
        hook("getMediaSource", "playback", requiresSeedData = true, suites = listOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.PLAYBACK, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL), desc = "Resolve stream URL/format/headers/DRM/SABR config"),
        hook("acquireDrmLicense", "playback", requiresSeedData = true, suites = listOf(PluginTestSuiteId.PLAYBACK, PluginTestSuiteId.COMPATIBILITY, PluginTestSuiteId.FULL), desc = "Exchange MediaDrm song license challenge"),
        hook("getLyric", "lyrics", requiresSeedData = true, suites = listOf(PluginTestSuiteId.LYRICS, PluginTestSuiteId.REGRESSION, PluginTestSuiteId.FULL), desc = "Fetch structured, YRC, LRC, or translated lyrics"),
        hook("getAvailableQualities", "playback", requiresSeedData = true, suites = listOf(PluginTestSuiteId.PLAYBACK, PluginTestSuiteId.FULL), desc = "Query track-level available quality tiers"),
        // Authentication (4: 2 top-level + 2 nested QR hooks)
        hook("getAuthStatus", "auth", suites = listOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.AUTH, PluginTestSuiteId.FULL), desc = "Query current login status and sanitized account profile"),
        hook("logout", "auth", isMutation = true, requiresAuth = true, requiresHumanInteraction = true, suites = listOf(PluginTestSuiteId.AUTH, PluginTestSuiteId.FULL), desc = "Sign out active plugin account session"),
        hook("qrAuth.createQr", "auth", requiresHumanInteraction = true, suites = listOf(PluginTestSuiteId.AUTH, PluginTestSuiteId.FULL), desc = "Create QR code login session token"),
        hook("qrAuth.pollQr", "auth", requiresSeedData = true, requiresHumanInteraction = true, suites = listOf(PluginTestSuiteId.AUTH, PluginTestSuiteId.FULL), desc = "Poll QR code authorization status"),
        // Account library reads & recommendations (10)
        hook("getUserPlaylists", "library", requiresAuth = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.AUTH, PluginTestSuiteId.FULL), desc = "List signed-in user playlists"),
        hook("getUserLikedSongs", "library", requiresAuth = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Paginate signed-in user liked songs"),
        hook("getUserLikedSongIds", "library", requiresAuth = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Fetch signed-in user liked song IDs"),
        hook("getUserSavedAlbums", "library", requiresAuth = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Paginate saved albums"),
        hook("getUserFollowedArtists", "library", requiresAuth = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Paginate followed artists"),
        hook("getUserRecentSongs", "library", requiresAuth = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Fetch recent play history songs"),
        hook("getDailyRecommendSongs", "library", requiresAuth = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Fetch personalized daily recommended tracks"),
        hook("getDailyRecommendPlaylists", "library", requiresAuth = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Fetch personalized daily recommended playlists"),
        hook("getPersonalFm", "library", requiresAuth = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Fetch personal radio/FM tracks"),
        hook("getPlayQueue", "library", requiresAuth = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Read cross-device remote play queue snapshot"),
        // Account & playlist mutations (11)
        hook("setSongLiked", "mutation", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLAYLIST_WRITE, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Toggle liked status on a track"),
        hook("setSongRating", "mutation", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLAYLIST_WRITE, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Set or clear 1..5 star rating on a track"),
        hook("savePlayQueue", "mutation", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLAYLIST_WRITE, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Persist local play queue snapshot remotely"),
        hook("checkCollectionSaved", "library", requiresAuth = true, requiresSeedData = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Check whether a collection is saved or subscribed"),
        hook("setCollectionSaved", "mutation", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLAYLIST_WRITE, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Subscribe or unsubscribe a collection"),
        hook("createPlaylist", "mutation", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLAYLIST_WRITE, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Create a remote playlist"),
        hook("deletePlaylist", "mutation", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLAYLIST_WRITE, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Delete a remote playlist"),
        hook("addSongsToPlaylist", "mutation", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLAYLIST_WRITE, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Add tracks to a remote playlist"),
        hook("removeSongsFromPlaylist", "mutation", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLAYLIST_WRITE, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Remove tracks from a remote playlist"),
        hook("renamePlaylist", "mutation", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLAYLIST_WRITE, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Rename a remote playlist"),
        hook("reorderPlaylistTracks", "mutation", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLAYLIST_WRITE, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Reorder tracks inside a remote playlist"),
        // First-class podcasts (4)
        hook("getPodcastInfo", "podcast", requiresSeedData = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Fetch podcast metadata and paginated episodes"),
        hook("getPodcastEpisodes", "podcast", requiresSeedData = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Fetch paginated episodes for a podcast"),
        hook("getUserSubscribedPodcasts", "podcast", requiresAuth = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "List signed-in user subscribed podcasts"),
        hook("getRecommendPodcasts", "podcast", suites = listOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "List recommended podcasts"),
        // Declarative extensions (3)
        hook("getLibrarySections", "extension", suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.COMPATIBILITY, PluginTestSuiteId.FULL), desc = "Fetch dynamic custom Library section specs"),
        hook("getLibrarySectionItems", "extension", requiresSeedData = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Paginate items inside a custom Library section"),
        hook("getHomeSections", "extension", suites = listOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.LIBRARY, PluginTestSuiteId.COMPATIBILITY, PluginTestSuiteId.FULL), desc = "Fetch declarative Home shelf composition"),
        // Cover art, scrobble, radio discovery, extended playlist writes, share management & catalog sync (11)
        hook("getCoverArt", "playback", requiresSeedData = true, suites = listOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.PLAYBACK, PluginTestSuiteId.FULL), desc = "Resolve cover artwork URL and failover candidates for an opaque artwork ID"),
        hook("scrobble", "playback", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLUGIN_TEST_PLAYBACK, suites = listOf(PluginTestSuiteId.PLAYBACK, PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Submit now-playing, threshold, track-end, or podcast progress scrobble events with playback metrics and source context"),
        hook("getSimilarSongs", "discovery", requiresSeedData = true, suites = listOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.FULL), desc = "Fetch similar songs for radio/autoplay continuation"),
        hook("getRandomSongs", "discovery", suites = listOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.SEARCH, PluginTestSuiteId.FULL), desc = "Fetch randomized tracks filtered by genre or music folder"),
        hook("updatePlaylistMetadata", "mutation", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLAYLIST_WRITE, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Update remote playlist title, description, or visibility"),
        hook("replacePlaylistTracks", "mutation", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLAYLIST_WRITE, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Atomically replace remote playlist track order"),
        hook("listShares", "share", requiresAuth = true, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "List active external shares for the signed-in account"),
        hook("deleteShare", "mutation", isMutation = true, requiresAuth = true, requiresSeedData = true, scope = SCOPE_PLAYLIST_WRITE, suites = listOf(PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Revoke an existing external share by identifier"),
        hook("getMusicFolders", "catalog", suites = listOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "List source music folders / libraries for catalog scoping"),
        hook("getGenres", "catalog", suites = listOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "List catalog genres with song and album counts"),
        hook("syncCatalogPage", "catalog", suites = listOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.SEARCH, PluginTestSuiteId.LIBRARY, PluginTestSuiteId.FULL), desc = "Fetch a cursor-paginated catalog slice for full-catalog mirror sync"),
        hook("getAnimatedArtwork", "playback", requiresSeedData = true, suites = listOf(PluginTestSuiteId.PLAYBACK, PluginTestSuiteId.COMPATIBILITY, PluginTestSuiteId.FULL), desc = "Resolve optional animated album artwork video URLs and metadata for an album"),
        hook("getPlaybackContinuation", "playback", requiresSeedData = true, suites = listOf(PluginTestSuiteId.SEARCH, PluginTestSuiteId.FULL), desc = "Resolve ordered continuation tracks and optional source context after playing a single song"),
    )

    val LX_ENHANCER_ACTIONS: List<PluginTestHookDescriptor> = listOf(
        PluginTestHookDescriptor(
            hookName = LX_ACTION_MUSIC_URL,
            pluginKind = PluginKind.LX_ENHANCER,
            domain = "lx_enhancer",
            requiresSeedData = true,
            aliases = listOf("musicUrl"),
            defaultLayers = listOf(PluginTestLayer.CONTRACT, PluginTestLayer.RUNTIME),
            defaultSuites = listOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.PLAYBACK, PluginTestSuiteId.COMPATIBILITY, PluginTestSuiteId.FULL),
            requiredScopeWireName = SCOPE_PLUGIN_TEST_READ,
            description = "Resolve audio stream URL via LX Music v2.0+ musicUrl action",
        ),
        PluginTestHookDescriptor(
            hookName = LX_ACTION_LYRIC,
            pluginKind = PluginKind.LX_ENHANCER,
            domain = "lx_enhancer",
            requiresSeedData = true,
            aliases = listOf("lyric"),
            defaultLayers = listOf(PluginTestLayer.CONTRACT, PluginTestLayer.RUNTIME),
            defaultSuites = listOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.LYRICS, PluginTestSuiteId.COMPATIBILITY, PluginTestSuiteId.FULL),
            requiredScopeWireName = SCOPE_PLUGIN_TEST_READ,
            description = "Resolve lyrics via LX Music v2.0+ lyric action",
        ),
    )

    val ALL_HOOKS: List<PluginTestHookDescriptor> = PRIMARY_HOOKS + LX_ENHANCER_ACTIONS

    private val byNameOrAlias: Map<String, PluginTestHookDescriptor> = buildMap {
        for (entry in ALL_HOOKS) {
            put(entry.hookName, entry)
            for (alias in entry.aliases) {
                put(alias, entry)
            }
        }
    }

    fun findHook(rawName: String): PluginTestHookDescriptor? = byNameOrAlias[rawName.trim()]

    fun hooksForKind(kind: PluginKind): List<PluginTestHookDescriptor> = when (kind) {
        PluginKind.PRIMARY -> PRIMARY_HOOKS
        PluginKind.LX_ENHANCER -> LX_ENHANCER_ACTIONS
    }

    /**
     * Classifies hook availability strictly from actual exported hook names (or LX enhancer
     * actions) plus granted scopes, login state, and seed-data presence.
     */
    fun classifyCapabilities(
        pluginKind: PluginKind,
        exportedHooks: Set<String>,
        lxEnhancerActions: Set<String> = emptySet(),
        grantedScopeWireNames: Set<String> = emptySet(),
        authLoggedIn: Boolean = false,
        hasSeedData: Boolean = false,
    ): List<PluginTestCapabilityEntry> {
        val normalizedExports = exportedHooks.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val normalizedLxActions = lxEnhancerActions.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val normalizedScopes = grantedScopeWireNames.map { it.trim().lowercase(Locale.ROOT) }.toSet()

        return hooksForKind(pluginKind).map { descriptor ->
            val exported = when (pluginKind) {
                PluginKind.PRIMARY -> descriptor.hookName in normalizedExports ||
                    descriptor.aliases.any { it in normalizedExports }
                PluginKind.LX_ENHANCER -> descriptor.hookName in normalizedLxActions ||
                    descriptor.aliases.any { it in normalizedLxActions }
            }
            val requiredScopes = buildList {
                add(SCOPE_PLUGIN_TEST_READ)
                if (descriptor.requiredScopeWireName != SCOPE_PLUGIN_TEST_READ) {
                    add(descriptor.requiredScopeWireName)
                }
            }
            if (!exported) {
                PluginTestCapabilityEntry(
                    hookName = descriptor.hookName,
                    exported = false,
                    availability = PluginHookAvailability.UNSUPPORTED_WITH_REASON,
                    reason = "Plugin does not export '${descriptor.hookName}'",
                    requiredScopes = requiredScopes,
                    supportedLayers = emptyList(),
                )
            } else {
                val missingScopes = requiredScopes.filterNot { it in normalizedScopes }
                val (availability, reason) = when {
                    descriptor.requiresHumanInteraction ->
                        PluginHookAvailability.REQUIRES_HUMAN_INTERACTION to
                            "Hook '${descriptor.hookName}' requires interactive user action"
                    missingScopes.isNotEmpty() ->
                        PluginHookAvailability.REQUIRES_EXTRA_SCOPE to
                            "Missing required scope(s): ${missingScopes.joinToString(",")}"
                    descriptor.requiresAuth && !authLoggedIn ->
                        PluginHookAvailability.REQUIRES_HUMAN_INTERACTION to
                            "Hook '${descriptor.hookName}' requires an authenticated plugin account"
                    descriptor.requiresSeedData && !hasSeedData ->
                        PluginHookAvailability.REQUIRES_SEED_DATA to
                            "Hook '${descriptor.hookName}' requires seed entity or parameters"
                    else -> PluginHookAvailability.AUTO_SUPPORTED to null
                }
                PluginTestCapabilityEntry(
                    hookName = descriptor.hookName,
                    exported = true,
                    availability = availability,
                    reason = reason,
                    requiredScopes = requiredScopes,
                    supportedLayers = descriptor.defaultLayers,
                )
            }
        }
    }

    /**
     * Deterministically maps observed execution signals to one of the 11 verified root-cause
     * categories, falling back to [PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE] when
     * evidence is insufficient.
     */
    fun classifyRootCause(
        businessErrorCode: String? = null,
        httpStatus: Int? = null,
        failedStage: String? = null,
        contractChecksFailed: Boolean = false,
        staleCacheDetected: Boolean = false,
        uiInconsistencyDetected: Boolean = false,
        playbackEngineFailed: Boolean = false,
        hostParseFailed: Boolean = false,
    ): PluginTestRootCauseCategory {
        val code = businessErrorCode?.trim()?.uppercase(Locale.ROOT).orEmpty()
        val stage = failedStage?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            staleCacheDetected -> PluginTestRootCauseCategory.STALE_CACHE_INTERFERENCE
            uiInconsistencyDetected -> PluginTestRootCauseCategory.UI_OR_DATA_INCONSISTENCY
            playbackEngineFailed || stage.contains("playback_engine") || stage.contains("media3") ->
                PluginTestRootCauseCategory.PLAYBACK_ENGINE_ERROR
            code == PluginErrorCode.RATE_LIMITED.name || httpStatus == 429 ->
                PluginTestRootCauseCategory.RATE_LIMITED
            code == PluginErrorCode.AUTH_EXPIRED.name ||
                code == PluginErrorCode.AUTH_REQUIRED.name ||
                code == PluginErrorCode.VERIFICATION_REQUIRED.name ||
                httpStatus == 401 ->
                PluginTestRootCauseCategory.AUTH_EXPIRED_OR_MISSING
            stage.contains("manifest") || stage.contains("package") ->
                PluginTestRootCauseCategory.MANIFEST_ERROR
            code == PluginErrorCode.SCRIPT_ERROR.name || stage.contains("js_") || stage.contains("sandbox") ->
                PluginTestRootCauseCategory.JS_SYNTAX_OR_RUNTIME_ERROR
            hostParseFailed || code == PluginErrorCode.INVALID_RESPONSE.name || stage.contains("parse") ->
                PluginTestRootCauseCategory.HOST_PARSE_FAILURE
            contractChecksFailed || stage.contains("contract") ->
                PluginTestRootCauseCategory.CONTRACT_MISMATCH
            code == PluginErrorCode.NETWORK.name ||
                code == PluginErrorCode.TIMEOUT.name ||
                code == PluginErrorCode.GEO_RESTRICTED.name ||
                code == PluginErrorCode.SUBSCRIPTION_REQUIRED.name ||
                (httpStatus != null && httpStatus >= 500) ||
                httpStatus == 403 ->
                PluginTestRootCauseCategory.UPSTREAM_PLATFORM_ERROR
            code == PluginErrorCode.UNAVAILABLE.name ||
                code == PluginErrorCode.UNSUPPORTED.name ||
                stage.contains("hook") ->
                PluginTestRootCauseCategory.HOOK_IMPLEMENTATION_ERROR
            else -> PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE
        }
    }

    private fun hook(
        name: String,
        domain: String,
        isMutation: Boolean = false,
        requiresAuth: Boolean = false,
        requiresHumanInteraction: Boolean = false,
        requiresSeedData: Boolean = false,
        aliases: List<String> = emptyList(),
        scope: String = SCOPE_PLUGIN_TEST_READ,
        suites: List<PluginTestSuiteId>,
        desc: String,
    ): PluginTestHookDescriptor = PluginTestHookDescriptor(
        hookName = name,
        pluginKind = PluginKind.PRIMARY,
        domain = domain,
        isMutation = isMutation,
        requiresAuth = requiresAuth,
        requiresHumanInteraction = requiresHumanInteraction,
        requiresSeedData = requiresSeedData,
        aliases = aliases,
        defaultLayers = listOf(PluginTestLayer.CONTRACT, PluginTestLayer.RUNTIME),
        defaultSuites = suites,
        requiredScopeWireName = scope,
        description = desc,
    )
}
