package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.missingSeedOutcome
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.parseQualityTier
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.reconstructAlbum
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.reconstructArtist
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.reconstructPlaylist
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.reconstructPodcast
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.reconstructSong
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.sanitizeResolvedStreamOutcome
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.toLyricProbe
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.toProducedEntity
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionOutcome
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionRequest
import com.amplayer.navidrome.core.automation.plugintest.PluginTestProducedEntity
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginDiagnosticRedactor
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginPlaybackContinuationContext
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import com.amplayer.navidrome.core.source.PluginRecommendTag
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginTrafficBudgetTracker
import com.amplayer.navidrome.core.source.StreamResolutionHints
import com.amplayer.navidrome.core.source.StreamUrlResolver
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory

/**
 * Executes the 34 canonical (35 including `getShareUrl` alias) catalog, discovery, playback-read,
 * cover-art, animated-artwork, lyrics, podcast, radio, catalog-sync, and declarative extension
 * primary plugin hooks against real host [MusicSource] and media resolvers.
 */
internal object AppPluginTestCatalogHooks {

    val SUPPORTED_HOOKS: Set<String> = setOf(
        "search",
        "getSearchSuggestions",
        "getRecommendSheetTags",
        "getRecommendSheetsByTag",
        "getTopLists",
        "getTopListDetail",
        "getAlbumInfo",
        "getMusicSheetInfo",
        "getArtistWorks",
        "getArtistInfo",
        "getArtistSections",
        "getArtistSectionItems",
        "importMusicSheet",
        "importMusicItem",
        "getShareLink",
        "getShareUrl",
        "getMediaSource",
        "acquireDrmLicense",
        "getLyric",
        "getAvailableQualities",
        "getCoverArt",
        "getAnimatedArtwork",
        "getPlaybackContinuation",
        "getSimilarSongs",
        "getRandomSongs",
        "getMusicFolders",
        "getGenres",
        "syncCatalogPage",
        "getPodcastInfo",
        "getPodcastEpisodes",
        "getUserSubscribedPodcasts",
        "getRecommendPodcasts",
        "getLibrarySections",
        "getLibrarySectionItems",
        "getHomeSections",
    )

    suspend fun execute(
        source: MusicSource,
        serverId: ServerId,
        request: PluginTestHookExecutionRequest,
        budgetTracker: PluginTrafficBudgetTracker,
        streamUrlResolver: StreamUrlResolver?,
        lyricsResolver: PluginLyricsResolver?,
        drmLicenseResolver: PluginDrmLicenseResolver?,
        startMonoMs: Long,
        nowMonoMs: () -> Long,
    ): PluginTestHookExecutionOutcome? {
        val elapsed: () -> Long = { (nowMonoMs() - startMonoMs).coerceAtLeast(0L) }
        val page = request.params["page"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        return when (request.hookName) {
            "search" -> handleSearch(source, request, page, budgetTracker, elapsed)
            "getSearchSuggestions" -> {
                val query = request.params["query"]?.trim()?.takeIf { it.isNotEmpty() } ?: "music"
                val suggestions = source.getSearchSuggestions(query).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "suggestions=${suggestions.size}", entityCount = suggestions.size)
            }
            "getRecommendSheetTags" -> {
                val groups = source.getRecommendSheetTags().getOrThrow()
                val totalTags = groups.pinned.size + groups.groups.sumOf { it.tags.size }
                okOutcome(budgetTracker, elapsed(), "pinned=${groups.pinned.size}, groups=${groups.groups.size}", entityCount = totalTags)
            }
            "getRecommendSheetsByTag" -> {
                val tagId = request.params["tagId"]?.trim()?.takeIf { it.isNotEmpty() }
                val tagTitle = request.params["tagTitle"]?.trim()?.takeIf { it.isNotEmpty() } ?: tagId
                val tag = if (tagId != null && tagTitle != null) PluginRecommendTag(tagId, tagTitle) else null
                val res = source.getRecommendSheetsByTag(tag, page).getOrThrow()
                val emitted = res.items.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "playlists=${emitted.size}, isEnd=${res.isEnd}", emitted.size, emitted)
            }
            "getTopLists" -> {
                val groups = source.getTopLists().getOrThrow()
                val emitted = groups.flatMap { g -> g.items.map { it.toProducedEntity() } }
                okOutcome(budgetTracker, elapsed(), "groups=${groups.size}, charts=${emitted.size}", emitted.size, emitted)
            }
            "getTopListDetail" -> {
                val topList = reconstructPlaylist(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getTopListDetail", "playlistId")
                val detail = source.getTopListDetail(topList, page).getOrThrow()
                val emitted = detail.songs.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "songs=${emitted.size}, isEnd=${detail.isEnd}", emitted.size, emitted)
            }
            "getAlbumInfo" -> {
                val album = reconstructAlbum(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getAlbumInfo", "albumId")
                val detail = source.getAlbumDetail(album, page).getOrThrow()
                val emitted = detail.songs.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "album=${detail.album.id}, songs=${emitted.size}", emitted.size, emitted)
            }
            "getMusicSheetInfo" -> {
                val playlist = reconstructPlaylist(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getMusicSheetInfo", "playlistId")
                val detail = source.getPlaylistDetail(playlist, page).getOrThrow()
                val emitted = detail.songs.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "playlist=${detail.playlist.id}, songs=${emitted.size}", emitted.size, emitted)
            }
            "getArtistWorks" -> {
                val artist = reconstructArtist(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getArtistWorks", "artistId")
                val type = PluginSearchType.fromMusicFreeKey(request.params["type"]) ?: PluginSearchType.SONG
                val res = source.getArtistWorks(artist, type, page).getOrThrow()
                val emitted = res.songs.map { it.toProducedEntity() } + res.albums.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "type=${type.musicFreeKey}, items=${emitted.size}", emitted.size, emitted)
            }
            "getArtistInfo" -> {
                val artist = reconstructArtist(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getArtistInfo", "artistId")
                val info = source.getArtistInfo(artist).getOrThrow()
                val emitted = info?.similarArtists.orEmpty().map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "hasInfo=${info != null}, similar=${emitted.size}", emitted.size, emitted)
            }
            "getArtistSections" -> {
                val artist = reconstructArtist(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getArtistSections", "artistId")
                val res = source.getArtistSections(artist).getOrThrow()
                val emitted = res?.sections.orEmpty().flatMap { sec -> sec.items.map(::shelfItemToProduced) }
                okOutcome(budgetTracker, elapsed(), "sections=${res?.sections?.size ?: 0}, items=${emitted.size}", emitted.size, emitted)
            }
            "getArtistSectionItems" -> {
                val artist = reconstructArtist(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getArtistSectionItems", "artistId")
                val sectionId = request.params["sectionId"]?.trim()?.takeIf { it.isNotEmpty() } ?: "top"
                val itemType = PluginItemType.fromWireValue(request.params["itemType"]) ?: PluginItemType.SONG
                val cursor = request.params["cursor"]?.trim()?.takeIf { it.isNotEmpty() }
                val res = source.getArtistSectionItems(artist, sectionId, itemType, page, cursor).getOrThrow()
                val emitted = res.items.map(::shelfItemToProduced)
                okOutcome(budgetTracker, elapsed(), "section=$sectionId, items=${emitted.size}, isEnd=${res.isEnd}", emitted.size, emitted)
            }
            "importMusicSheet" -> {
                val urlLike = request.params["url"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: request.params["urlLike"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return missingSeedOutcome("importMusicSheet", "urlLike")
                val imported = source.importMusicSheet(urlLike).getOrThrow()
                val emitted = listOf(imported.playlist.toProducedEntity()) + imported.songs.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "playlist=${imported.playlist.id}, songs=${imported.songs.size}", imported.songs.size, emitted)
            }
            "importMusicItem" -> {
                val urlLike = request.params["url"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: request.params["urlLike"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return missingSeedOutcome("importMusicItem", "urlLike")
                val song = source.importMusicItem(urlLike).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "song=${song.id}", 1, listOf(song.toProducedEntity()))
            }
            "getShareLink", "getShareUrl" -> {
                val targetType = PluginShareTargetType.fromWireKey(request.params["itemType"])
                    ?: mapEntityKindToShareType(request.resolvedEntity?.kind)
                val targetId = request.resolvedEntity?.entityId ?: request.params["id"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return missingSeedOutcome("getShareLink", "id")
                val link = source.getShareLink(targetType, targetId, request.resolvedEntity?.sourcePayloadJson).getOrThrow()
                val safeUrl = link?.url?.let(PluginDiagnosticRedactor::redactUrl) ?: "null"
                val isHttp = link == null || link.url.startsWith("http://", true) || link.url.startsWith("https://", true)
                PluginTestHookExecutionOutcome(
                    ok = isHttp,
                    actual = "shareUrl=$safeUrl",
                    durationMs = elapsed(),
                    httpRequestCount = budgetTracker.httpRequestsUsed(),
                    entityCount = if (link != null) 1 else 0,
                    contractChecks = listOf(PluginTestContractCheck("share_url_http_scheme", isHttp, "http(s):// or null", safeUrl)),
                    failedStage = if (isHttp) null else "share_link_contract",
                    rootCauseCategory = if (isHttp) null else PluginTestRootCauseCategory.CONTRACT_MISMATCH,
                )
            }
            "getMediaSource" -> {
                val song = reconstructSong(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getMediaSource", "songId")
                val tier = parseQualityTier(request.params["quality"])
                val resolved = if (streamUrlResolver != null) {
                    streamUrlResolver.resolveStream(song, tier, StreamResolutionHints(forceRefresh = request.bypassCache))
                } else {
                    source.resolveStream(song, tier, StreamResolutionHints(forceRefresh = request.bypassCache))
                }
                sanitizeResolvedStreamOutcome(resolved, budgetTracker, elapsed(), request.bypassCache)
            }
            "acquireDrmLicense" -> handleAcquireDrmLicense(serverId, request, drmLicenseResolver, budgetTracker, elapsed)
            "getLyric" -> {
                val song = reconstructSong(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getLyric", "songId")
                val raw = lyricsResolver?.fetchRawLyrics(song) ?: source.fetchRawLyrics(song)
                val probe = raw?.let(::toLyricProbe)
                okOutcome(
                    budgetTracker = budgetTracker,
                    durationMs = elapsed(),
                    actual = if (raw == null || raw.isEmpty) "empty lyrics" else "lrc=${!raw.rawLrc.isNullOrBlank()}, yrc=${!raw.rawYrc.isNullOrBlank()}, lines=${raw.lines.size}",
                    entityCount = if (raw == null || raw.isEmpty) 0 else 1,
                    lyricProbe = probe,
                )
            }
            "getAvailableQualities" -> {
                val song = reconstructSong(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getAvailableQualities", "songId")
                val tiers = source.getAvailableQualities(song).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "qualities=${tiers.joinToString(",") { it.name }}", tiers.size)
            }
            "getPodcastInfo" -> {
                val podcast = reconstructPodcast(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getPodcastInfo", "podcastId")
                val sort = PodcastEpisodeSortOrder.fromWireValue(request.params["sortOrder"])
                val detail = source.getPodcastDetail(podcast, page, sort).getOrThrow()
                val emitted = detail.episodes.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "podcast=${detail.podcast.id}, episodes=${emitted.size}", emitted.size, emitted)
            }
            "getPodcastEpisodes" -> {
                val podcast = reconstructPodcast(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getPodcastEpisodes", "podcastId")
                val sort = PodcastEpisodeSortOrder.fromWireValue(request.params["sortOrder"])
                val episodes = source.getPodcastEpisodes(podcast, page, sort).getOrThrow()
                val emitted = episodes.items.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "episodes=${emitted.size}, isEnd=${episodes.isEnd}", emitted.size, emitted)
            }
            "getUserSubscribedPodcasts" -> {
                val res = source.getUserSubscribedPodcasts(page).getOrThrow()
                val emitted = res.items.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "podcasts=${emitted.size}, isEnd=${res.isEnd}", emitted.size, emitted)
            }
            "getRecommendPodcasts" -> {
                val res = source.getRecommendPodcasts(page).getOrThrow()
                val emitted = res.items.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "podcasts=${emitted.size}, isEnd=${res.isEnd}", emitted.size, emitted)
            }
            "getLibrarySections" -> {
                val sections = source.getLibrarySections().getOrThrow()
                val emitted = sections.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "sections=${sections.size}", sections.size, emitted)
            }
            "getLibrarySectionItems" -> handleLibrarySectionItems(source, request, page, budgetTracker, elapsed)
            "getHomeSections" -> {
                val feed = source.loadHomeFeed().getOrThrow()
                val emitted = feed.heroItems.map(::shelfItemToProduced) +
                    feed.sections.flatMap { sec -> sec.items.map(::shelfItemToProduced) }
                okOutcome(budgetTracker, elapsed(), "hero=${feed.heroItems.size}, sections=${feed.sections.size}", emitted.size, emitted)
            }
            "getCoverArt" -> {
                val coverArtId = request.params["coverArtId"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: request.resolvedEntity?.entityId
                    ?: return missingSeedOutcome("getCoverArt", "coverArtId")
                val sizePx = request.params["sizePx"]?.toIntOrNull()?.takeIf { it > 0 }
                val candidates = source.resolveCoverArtCandidates(coverArtId, sizePx).getOrThrow()
                val allHttp = candidates.all { it.url.startsWith("http://", true) || it.url.startsWith("https://", true) }
                val firstSafe = candidates.firstOrNull()?.url?.let(PluginDiagnosticRedactor::redactUrl) ?: "none"
                PluginTestHookExecutionOutcome(
                    ok = allHttp,
                    actual = "candidates=${candidates.size}, firstUrl=$firstSafe",
                    durationMs = elapsed(),
                    httpRequestCount = budgetTracker.httpRequestsUsed(),
                    entityCount = candidates.size,
                    contractChecks = listOf(PluginTestContractCheck("cover_art_http_scheme", allHttp, "http(s):// candidates", firstSafe)),
                    failedStage = if (allHttp) null else "cover_art_contract",
                    rootCauseCategory = if (allHttp) null else PluginTestRootCauseCategory.CONTRACT_MISMATCH,
                )
            }
            "getAnimatedArtwork" -> {
                val album = reconstructAlbum(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getAnimatedArtwork", "albumId")
                val spec = source.getAnimatedArtwork(album).getOrThrow()
                val urls = listOfNotNull(spec?.squareVideoUrl, spec?.tallVideoUrl, spec?.previewFrameUrl)
                val validScheme = urls.all {
                    it.startsWith("http://", true) || it.startsWith("https://", true) ||
                        it.startsWith("file://", true) || it.startsWith("content://", true)
                }
                val safeUrl = spec?.preferredVideoUrl(preferTall = true)?.let(PluginDiagnosticRedactor::redactUrl) ?: "null"
                PluginTestHookExecutionOutcome(
                    ok = validScheme,
                    actual = "hasSpec=${spec != null}, sourceKind=${spec?.sourceKind?.wireKey ?: "none"}, url=$safeUrl",
                    durationMs = elapsed(),
                    httpRequestCount = budgetTracker.httpRequestsUsed(),
                    entityCount = if (spec?.hasPlayableVideo == true) 1 else 0,
                    contractChecks = listOf(PluginTestContractCheck("animated_artwork_url_scheme", validScheme, "http(s):// or null", safeUrl)),
                    failedStage = if (validScheme) null else "animated_artwork_contract",
                    rootCauseCategory = if (validScheme) null else PluginTestRootCauseCategory.CONTRACT_MISMATCH,
                )
            }
            "getSimilarSongs" -> {
                val song = reconstructSong(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getSimilarSongs", "songId")
                val count = request.params["count"]?.toIntOrNull()?.coerceIn(1, 200) ?: 20
                val songs = source.getSimilarSongs(song, count).getOrThrow()
                val emitted = songs.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "similarSongs=${emitted.size}", emitted.size, emitted)
            }
            "getPlaybackContinuation" -> {
                val song = reconstructSong(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("getPlaybackContinuation", "songId")
                val ctx = PluginPlaybackContinuationContext(
                    entryPoint = request.params["entryPoint"]?.trim()?.takeIf { it.isNotEmpty() } ?: "search",
                    maxItems = request.params["maxItems"]?.toIntOrNull() ?: 100,
                )
                val res = source.getPlaybackContinuation(song, ctx).getOrThrow()
                val emitted = res.songs.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "continuationSongs=${emitted.size}, hasContext=${res.sourceContext != null}", emitted.size, emitted)
            }
            "getRandomSongs" -> {
                val req = PluginRandomSongsRequest(
                    size = request.params["size"]?.toIntOrNull() ?: 20,
                    genre = request.params["genre"]?.trim()?.takeIf { it.isNotEmpty() },
                    musicFolderId = request.params["musicFolderId"]?.trim()?.takeIf { it.isNotEmpty() },
                )
                val songs = source.getRandomSongs(req).getOrThrow()
                val emitted = songs.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "randomSongs=${emitted.size}", emitted.size, emitted)
            }
            "getMusicFolders" -> {
                val folders = source.getMusicFolders().getOrThrow()
                okOutcome(budgetTracker, elapsed(), "musicFolders=${folders.size}", folders.size)
            }
            "getGenres" -> {
                val genres = source.getGenres().getOrThrow()
                okOutcome(budgetTracker, elapsed(), "genres=${genres.size}", genres.size)
            }
            "syncCatalogPage" -> {
                val scope = CatalogSyncScope.fromWireKey(request.params["scope"]) ?: CatalogSyncScope.SONGS
                val limit = request.params["limit"]?.toIntOrNull() ?: 5
                val cursor = request.params["cursor"]?.trim()?.takeIf { it.isNotEmpty() }
                val res = source.syncCatalogPage(CatalogSyncPageRequest(scope = scope, cursor = cursor, limit = limit)).getOrThrow()
                val emitted = res.songs.map { it.toProducedEntity() } +
                    res.albums.map { it.toProducedEntity() } +
                    res.artists.map { it.toProducedEntity() } +
                    res.playlists.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "scope=${res.scope.wireKey}, items=${res.itemCount}, isEnd=${res.isEnd}", res.itemCount, emitted)
            }
            else -> null
        }
    }

    private suspend fun handleSearch(
        source: MusicSource,
        request: PluginTestHookExecutionRequest,
        page: Int,
        budgetTracker: PluginTrafficBudgetTracker,
        elapsed: () -> Long,
    ): PluginTestHookExecutionOutcome {
        val query = request.params["query"]?.trim()?.takeIf { it.isNotEmpty() } ?: "test"
        val rawType = request.params["type"]?.trim().orEmpty()
        val customTab = source.customSearchTabs.firstOrNull { it.id.equals(rawType, ignoreCase = true) }
        val result = if (customTab != null) {
            source.searchCustomTab(customTab, query, page).getOrThrow()
        } else {
            val type = PluginSearchType.fromMusicFreeKey(rawType) ?: PluginSearchType.SONG
            source.search(query, type, page).getOrThrow()
        }
        val emitted = result.songs.map { it.toProducedEntity() } +
            result.albums.map { it.toProducedEntity() } +
            result.artists.map { it.toProducedEntity() } +
            result.playlists.map { it.toProducedEntity() } +
            result.podcasts.map { it.toProducedEntity() }
        return okOutcome(
            budgetTracker = budgetTracker,
            durationMs = elapsed(),
            actual = "query='$query', type=${result.type.musicFreeKey}, count=${emitted.size}, isEnd=${result.isEnd}",
            entityCount = emitted.size,
            emitted = emitted,
            cacheHit = if (request.bypassCache) false else null,
        )
    }

    private suspend fun handleLibrarySectionItems(
        source: MusicSource,
        request: PluginTestHookExecutionRequest,
        page: Int,
        budgetTracker: PluginTrafficBudgetTracker,
        elapsed: () -> Long,
    ): PluginTestHookExecutionOutcome {
        val sectionId = request.resolvedEntity?.entityId
            ?: request.params["sectionId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return missingSeedOutcome("getLibrarySectionItems", "sectionId")
        val spec = source.librarySections.firstOrNull { it.id == sectionId } ?: PluginLibrarySectionSpec(
            id = sectionId,
            title = request.resolvedEntity?.title?.takeIf { it.isNotBlank() } ?: sectionId,
            itemType = PluginItemType.fromWireValue(request.resolvedEntity?.subtitle ?: request.params["itemType"])
                ?: PluginItemType.SONG,
        )
        val res = source.getLibrarySectionItems(spec, page).getOrThrow()
        val emitted = res.songs.map { it.toProducedEntity() } +
            res.albums.map { it.toProducedEntity() } +
            res.artists.map { it.toProducedEntity() } +
            res.playlists.map { it.toProducedEntity() } +
            res.podcasts.map { it.toProducedEntity() }
        return okOutcome(budgetTracker, elapsed(), "section=${spec.id}, items=${emitted.size}, isEnd=${res.isEnd}", emitted.size, emitted)
    }

    private suspend fun handleAcquireDrmLicense(
        serverId: ServerId,
        request: PluginTestHookExecutionRequest,
        drmLicenseResolver: PluginDrmLicenseResolver?,
        budgetTracker: PluginTrafficBudgetTracker,
        elapsed: () -> Long,
    ): PluginTestHookExecutionOutcome {
        val resolver = drmLicenseResolver ?: return PluginTestHookExecutionOutcome(
            ok = false,
            actual = "PluginDrmLicenseResolver is not registered",
            durationMs = elapsed(),
            failedStage = "drm_resolver_missing",
            rootCauseCategory = PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE,
        )
        val challenge = request.params["challenge"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return missingSeedOutcome("acquireDrmLicense", "challenge")
        val scheme = PluginDrmScheme.fromWireKey(request.params["scheme"]) ?: PluginDrmScheme.WIDEVINE
        val bytes = resolver.acquireDrmLicense(
            serverId = serverId,
            request = PluginDrmLicenseRequest(
                scheme = scheme,
                keyRequestBase64 = challenge,
                requestType = request.params["requestType"]?.trim()?.takeIf { it.isNotEmpty() } ?: "initial",
            ),
        ).getOrThrow()
        // Never expose raw license bytes or keys in reports; report byte length only.
        return okOutcome(budgetTracker, elapsed(), "drmScheme=${scheme.wireKey}, licenseBytes=${bytes.size}", entityCount = if (bytes.isNotEmpty()) 1 else 0)
    }

    private fun shelfItemToProduced(item: PluginShelfItem): PluginTestProducedEntity = when (item) {
        is PluginShelfItem.SongItem -> item.song.toProducedEntity()
        is PluginShelfItem.AlbumItem -> item.album.toProducedEntity()
        is PluginShelfItem.ArtistItem -> item.artist.toProducedEntity()
        is PluginShelfItem.PlaylistItem -> item.playlist.toProducedEntity()
        is PluginShelfItem.PodcastItem -> item.podcast.toProducedEntity()
    }

    private fun mapEntityKindToShareType(kind: PluginTestEntityKind?): PluginShareTargetType = when (kind) {
        PluginTestEntityKind.ALBUM -> PluginShareTargetType.ALBUM
        PluginTestEntityKind.ARTIST -> PluginShareTargetType.ARTIST
        PluginTestEntityKind.PLAYLIST -> PluginShareTargetType.PLAYLIST
        PluginTestEntityKind.PODCAST -> PluginShareTargetType.PODCAST
        PluginTestEntityKind.PODCAST_EPISODE -> PluginShareTargetType.PODCAST_EPISODE
        else -> PluginShareTargetType.SONG
    }

    private fun okOutcome(
        budgetTracker: PluginTrafficBudgetTracker,
        durationMs: Long,
        actual: String,
        entityCount: Int? = null,
        emitted: List<PluginTestProducedEntity> = emptyList(),
        cacheHit: Boolean? = null,
        lyricProbe: com.amplayer.navidrome.core.automation.plugintest.PluginTestLyricProbe? = null,
    ): PluginTestHookExecutionOutcome = PluginTestHookExecutionOutcome(
        ok = true,
        actual = actual,
        durationMs = durationMs,
        httpRequestCount = budgetTracker.httpRequestsUsed(),
        cacheHit = cacheHit,
        entityCount = entityCount,
        emittedEntities = emitted,
        lyricProbe = lyricProbe,
    )
}
