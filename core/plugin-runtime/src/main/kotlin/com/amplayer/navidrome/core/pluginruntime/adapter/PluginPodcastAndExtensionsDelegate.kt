package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginScriptException
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCustomSectionPage
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginTopListGroup
import com.amplayer.navidrome.core.source.SourceCapabilities
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * Handles podcast catalog/episodes/subscriptions, custom declarative library sections, and
 * two-phase concurrent `loadHomeFeed` synthesis.
 */
internal class PluginPodcastAndExtensionsDelegate(
    private val invoker: PluginMethodInvoker,
    private val mapper: PluginEntityMapper,
    private val payloadCodec: PluginPayloadCodec,
    private val catalogDelegate: PluginCatalogDelegate,
    private val accountLibraryDelegate: PluginAccountLibraryDelegate,
) {
    private data class CustomHomeSectionsPayload(
        val replaceDefault: Boolean = false,
        val heroItems: List<PluginShelfItem> = emptyList(),
        val sections: List<PluginHomeShelfSection> = emptyList(),
    )

    suspend fun getPodcastInfo(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        podcast: Podcast,
        page: Int = 1,
        sortOrder: PodcastEpisodeSortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
        codeBundle: PluginCodeBundle? = null,
    ): PluginPodcastDetail {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_PODCAST_INFO,
            args = buildJsonArray {
                add(payloadCodec.restorePodcastPayload(podcast))
                add(JsonPrimitive(safePage))
                add(buildJsonObject { put("sortOrder", JsonPrimitive(sortOrder.wireValue)) })
            },
            codeBundle = codeBundle,
        )
        val fallbackWithServer = podcast.copy(serverId = podcast.serverId ?: serverId)
        val obj = raw as? JsonObject
            ?: return PluginPodcastDetail(
                podcast = fallbackWithServer,
                episodes = persistentListOf(),
                isEnd = true,
                totalEpisodeCount = fallbackWithServer.episodeCount.takeIf { it > 0 },
                page = safePage,
            )
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val podcastObj = (obj["podcastItem"] as? JsonObject) ?: (obj["podcast"] as? JsonObject)
        val updatedPodcast = podcastObj?.let { mapper.mapPodcast(serverId, it, fallback = fallbackWithServer) }
            ?: fallbackWithServer
        val episodeArray = (obj["data"] as? JsonArray)
            ?: (obj["episodes"] as? JsonArray)
            ?: (obj["musicList"] as? JsonArray)
            ?: JsonArray(emptyList())
        val episodes = episodeArray.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let {
                mapper.mapPodcastEpisode(
                    serverId = serverId,
                    raw = it,
                    defaultPodcast = updatedPodcast,
                    defaultTrackNumber = if (safePage == 1) idx + 1 else null,
                )
            }
        }
        val declaredTotal = (
            obj.int("totalCount")
                ?: obj.int("totalEpisodeCount")
                ?: obj.int("total")
                ?: obj.int("episodeCount")
                ?: obj.int("programCount")
            )?.takeIf { it >= 0 }
        val effectiveCount = maxOf(updatedPodcast.episodeCount, declaredTotal ?: 0, episodes.size)
        val isEnd = declaredIsEnd || episodes.isEmpty()
        return PluginPodcastDetail(
            podcast = updatedPodcast.copy(episodeCount = effectiveCount),
            episodes = episodes.toImmutableList(),
            isEnd = isEnd,
            totalEpisodeCount = declaredTotal ?: effectiveCount.takeIf { it > 0 },
            page = safePage,
        )
    }

    suspend fun getPodcastEpisodes(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        podcast: Podcast,
        page: Int = 1,
        sortOrder: PodcastEpisodeSortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Song> {
        val safePage = page.coerceAtLeast(1)
        val raw = try {
            invoker.callMethod(
                pluginId = pluginId,
                scriptCode = scriptCode,
                userVariables = userVariables,
                methodPath = PluginHookRegistry.GET_PODCAST_EPISODES,
                args = buildJsonArray {
                    add(payloadCodec.restorePodcastPayload(podcast))
                    add(JsonPrimitive(safePage))
                    add(buildJsonObject { put("sortOrder", JsonPrimitive(sortOrder.wireValue)) })
                },
                codeBundle = codeBundle,
            )
        } catch (err: PluginScriptException) {
            if (err.message?.contains("Plugin method not found: getPodcastEpisodes", ignoreCase = true) == true) {
                val detail = getPodcastInfo(
                    pluginId = pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = userVariables,
                    podcast = podcast,
                    page = safePage,
                    sortOrder = sortOrder,
                    codeBundle = codeBundle,
                )
                return PluginCatalogPage(
                    items = detail.episodes,
                    page = safePage,
                    isEnd = detail.isEnd,
                )
            }
            throw err
        }
        val (arr, declaredIsEnd) = invoker.extractArrayAndIsEnd(raw)
        val episodes = arr.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let {
                mapper.mapPodcastEpisode(
                    serverId = serverId,
                    raw = it,
                    defaultPodcast = podcast,
                    defaultTrackNumber = if (safePage == 1) idx + 1 else null,
                )
            }
        }
        return PluginCatalogPage(
            items = episodes.toImmutableList(),
            page = safePage,
            isEnd = declaredIsEnd || episodes.isEmpty(),
        )
    }

    suspend fun getUserSubscribedPodcasts(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        page: Int = 1,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Podcast> {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_USER_SUBSCRIBED_PODCASTS,
            args = buildJsonArray { add(JsonPrimitive(safePage)) },
            codeBundle = codeBundle,
        )
        val (arr, declaredIsEnd) = invoker.extractArrayAndIsEnd(raw)
        val podcasts = arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapper.mapPodcast(serverId, it)?.copy(subscribed = true) }
        }
        return PluginCatalogPage(
            items = podcasts.toImmutableList(),
            page = safePage,
            isEnd = declaredIsEnd || podcasts.isEmpty(),
        )
    }

    suspend fun getRecommendPodcasts(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        page: Int = 1,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Podcast> {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_RECOMMEND_PODCASTS,
            args = buildJsonArray { add(JsonPrimitive(safePage)) },
            codeBundle = codeBundle,
        )
        val (arr, declaredIsEnd) = invoker.extractArrayAndIsEnd(raw)
        val podcasts = arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapper.mapPodcast(serverId, it) }
        }
        return PluginCatalogPage(
            items = podcasts.toImmutableList(),
            page = safePage,
            isEnd = declaredIsEnd || podcasts.isEmpty(),
        )
    }

    suspend fun getLibrarySections(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        fallbackSections: ImmutableList<PluginLibrarySectionSpec>,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<PluginLibrarySectionSpec> {
        val raw = try {
            invoker.callMethod(
                pluginId = pluginId,
                scriptCode = scriptCode,
                userVariables = userVariables,
                methodPath = PluginHookRegistry.GET_LIBRARY_SECTIONS,
                args = JsonArray(emptyList()),
                codeBundle = codeBundle,
            )
        } catch (err: PluginScriptException) {
            if (err.message?.contains("Plugin method not found: getLibrarySections", ignoreCase = true) == true) {
                return fallbackSections
            }
            throw err
        }
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["data"] as? JsonArray)
                ?: (raw["sections"] as? JsonArray)
                ?: (raw["librarySections"] as? JsonArray)
            else -> null
        } ?: return fallbackSections
        return PluginInspector.parseExtensionSpecs(
            rawLibrarySections = PluginInspector.parseRawLibrarySections(arr),
            rawHiddenCategories = emptyList(),
            rawCustomSearchTabs = emptyList(),
        ).librarySections.toImmutableList()
    }

    suspend fun getLibrarySectionItems(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        section: PluginLibrarySectionSpec,
        page: Int = 1,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCustomSectionPage {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_LIBRARY_SECTION_ITEMS,
            args = buildJsonArray {
                add(JsonPrimitive(section.id))
                add(JsonPrimitive(safePage))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
        val (arr, declaredIsEnd) = invoker.extractArrayAndIsEnd(raw)
        val totalCount = (obj?.int("totalCount") ?: obj?.int("total"))?.takeIf { it >= 0 }
        return when (section.itemType) {
            PluginItemType.SONG -> {
                val mapped = arr.mapIndexedNotNull { idx, elem ->
                    (elem as? JsonObject)?.let {
                        mapper.mapSong(serverId, it, defaultTrackNumber = if (safePage == 1) idx + 1 else null)
                    }
                }
                PluginCustomSectionPage(
                    songs = mapped.toImmutableList(),
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    totalCount = totalCount,
                    page = safePage,
                )
            }
            PluginItemType.ALBUM -> {
                val mapped = arr.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapAlbum(serverId, item) } }
                PluginCustomSectionPage(
                    albums = mapped.toImmutableList(),
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    totalCount = totalCount,
                    page = safePage,
                )
            }
            PluginItemType.ARTIST -> {
                val mapped = arr.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapArtist(serverId, item) } }
                PluginCustomSectionPage(
                    artists = mapped.toImmutableList(),
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    totalCount = totalCount,
                    page = safePage,
                )
            }
            PluginItemType.PLAYLIST -> {
                val mapped = arr.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapPlaylist(serverId, item) } }
                PluginCustomSectionPage(
                    playlists = mapped.toImmutableList(),
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    totalCount = totalCount,
                    page = safePage,
                )
            }
            PluginItemType.PODCAST -> {
                val mapped = arr.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapPodcast(serverId, item) } }
                PluginCustomSectionPage(
                    podcasts = mapped.toImmutableList(),
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    totalCount = totalCount,
                    page = safePage,
                )
            }
            PluginItemType.PODCAST_EPISODE -> {
                val mapped = arr.mapIndexedNotNull { idx, elem ->
                    (elem as? JsonObject)?.let {
                        mapper.mapPodcastEpisode(serverId, it, defaultTrackNumber = if (safePage == 1) idx + 1 else null)
                    }
                }
                PluginCustomSectionPage(
                    songs = mapped.toImmutableList(),
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    totalCount = totalCount,
                    page = safePage,
                )
            }
        }
    }

    /**
     * Synthesizes the native Listen Now Home feed using a two-phase concurrent strategy:
     *
     * - Phase 1 runs `getDailyRecommendPlaylists` (when eligible) and `getHomeSections` (when
     *   supported) concurrently. When `customHome.replaceDefault == true` and hero items are
     *   already satisfied (`customHome.heroItems` non-empty or `dailyPlaylists.size >= 6`), Phase 2
     *   is short-circuited completely while preserving `dailyRecommendPlaylists = dailyPlaylists`.
     * - Phase 2 runs `getRecommendSheetsByTag`, `getTopLists`, and `getRecommendPodcasts`
     *   concurrently whenever default sections or fallback `replaceDefault` hero items are needed.
     */
    suspend fun loadHomeFeed(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        capabilities: SourceCapabilities,
        isLoggedIn: Boolean = false,
        codeBundle: PluginCodeBundle? = null,
    ): PluginHomeShelfFeed = coroutineScope {
        val shouldLoadDaily = capabilities.supportsDailyRecommendPlaylists &&
            (isLoggedIn || !capabilities.supportsUserAuth)

        val (dailyPlaylists, customHome) = if (capabilities.supportsCustomHomeSections) {
            val dailyDeferred = async {
                if (shouldLoadDaily) {
                    safeHomeCall(persistentListOf()) {
                        accountLibraryDelegate.getDailyRecommendPlaylists(
                            pluginId = pluginId,
                            serverId = serverId,
                            scriptCode = scriptCode,
                            userVariables = userVariables,
                            codeBundle = codeBundle,
                        )
                    }
                } else {
                    persistentListOf()
                }
            }
            val customDeferred = async {
                safeHomeCall(null) {
                    fetchCustomHomeSections(
                        pluginId = pluginId,
                        serverId = serverId,
                        scriptCode = scriptCode,
                        userVariables = userVariables,
                        allowOpaqueCoverArtId = capabilities.supportsCoverArtResolution,
                        codeBundle = codeBundle,
                    )
                }
            }
            dailyDeferred.await() to customDeferred.await()
        } else {
            Pair<ImmutableList<Playlist>?, CustomHomeSectionsPayload?>(null, null)
        }

        val activeCustomHome = customHome?.takeIf {
            it.sections.isNotEmpty() || it.heroItems.isNotEmpty()
        }

        if (activeCustomHome != null && activeCustomHome.replaceDefault) {
            val resolvedDaily = dailyPlaylists ?: persistentListOf()
            if (activeCustomHome.heroItems.isNotEmpty() || resolvedDaily.size >= HERO_CARD_LIMIT) {
                val dailyHeroFallback = buildDailyHeroItems(resolvedDaily)
                val effectiveHero = activeCustomHome.heroItems.take(HERO_CARD_LIMIT).ifEmpty { dailyHeroFallback }
                return@coroutineScope PluginHomeShelfFeed(
                    heroItems = effectiveHero.toImmutableList(),
                    sections = activeCustomHome.sections.toImmutableList(),
                    dailyRecommendPlaylists = resolvedDaily,
                )
            }
            // replaceDefault = true with empty customHome.heroItems and < 6 daily items:
            // fetch only recommend sheets & top lists concurrently to populate fallback heroItems.
            val recDeferred = async {
                fetchRecommendSheetsWithTagFallback(pluginId, serverId, scriptCode, userVariables, capabilities, codeBundle)
            }
            val topDeferred = async {
                fetchTopListsSafe(pluginId, serverId, scriptCode, userVariables, capabilities, codeBundle)
            }
            val (fallbackHero, _) = buildDefaultHeroAndSections(
                dailyPlaylists = resolvedDaily,
                recommendPlaylists = recDeferred.await(),
                topListGroups = topDeferred.await(),
                recommendPodcasts = persistentListOf(),
            )
            return@coroutineScope PluginHomeShelfFeed(
                heroItems = fallbackHero.toImmutableList(),
                sections = activeCustomHome.sections.toImmutableList(),
                dailyRecommendPlaylists = resolvedDaily,
            )
        }

        val dailyDeferred: Deferred<ImmutableList<Playlist>>? = if (dailyPlaylists == null) {
            async {
                if (shouldLoadDaily) {
                    safeHomeCall(persistentListOf()) {
                        accountLibraryDelegate.getDailyRecommendPlaylists(
                            pluginId = pluginId,
                            serverId = serverId,
                            scriptCode = scriptCode,
                            userVariables = userVariables,
                            codeBundle = codeBundle,
                        )
                    }
                } else {
                    persistentListOf()
                }
            }
        } else {
            null
        }
        val recDeferred = async {
            fetchRecommendSheetsWithTagFallback(pluginId, serverId, scriptCode, userVariables, capabilities, codeBundle)
        }
        val topDeferred = async {
            fetchTopListsSafe(pluginId, serverId, scriptCode, userVariables, capabilities, codeBundle)
        }
        val podcastsDeferred = async {
            if (capabilities.supportsRecommendPodcasts) {
                safeHomeCall(persistentListOf()) {
                    getRecommendPodcasts(
                        pluginId = pluginId,
                        serverId = serverId,
                        scriptCode = scriptCode,
                        userVariables = userVariables,
                        page = 1,
                        codeBundle = codeBundle,
                    ).items
                }
            } else {
                persistentListOf()
            }
        }

        val resolvedDaily = dailyPlaylists ?: dailyDeferred!!.await()
        val (heroItems, sections) = buildDefaultHeroAndSections(
            dailyPlaylists = resolvedDaily,
            recommendPlaylists = recDeferred.await(),
            topListGroups = topDeferred.await(),
            recommendPodcasts = podcastsDeferred.await(),
        )

        if (activeCustomHome != null) {
            if (heroItems.isEmpty() && activeCustomHome.heroItems.isNotEmpty()) {
                heroItems.addAll(activeCustomHome.heroItems.take(HERO_CARD_LIMIT))
            }
            val existingIndexById = HashMap<String, Int>(sections.size)
            sections.forEachIndexed { idx, sec -> existingIndexById[sec.id] = idx }
            for (customSection in activeCustomHome.sections) {
                val existingIdx = existingIndexById[customSection.id]
                if (existingIdx != null) {
                    sections[existingIdx] = customSection
                } else {
                    existingIndexById[customSection.id] = sections.size
                    sections.add(customSection)
                }
            }
        }

        PluginHomeShelfFeed(
            heroItems = heroItems.toImmutableList(),
            sections = sections.toImmutableList(),
            dailyRecommendPlaylists = resolvedDaily,
        )
    }

    private suspend fun fetchRecommendSheetsWithTagFallback(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        capabilities: SourceCapabilities,
        codeBundle: PluginCodeBundle?,
    ): ImmutableList<Playlist> {
        if (!capabilities.supportsRecommendSheets) return persistentListOf()
        var recommendPlaylists = safeHomeCall(persistentListOf()) {
            catalogDelegate.getRecommendSheetsByTag(
                pluginId = pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = userVariables,
                tag = null,
                page = 1,
                codeBundle = codeBundle,
            ).items
        }
        if (recommendPlaylists.isEmpty()) {
            val firstTag = safeHomeCall(null) {
                catalogDelegate.getRecommendSheetTags(
                    pluginId = pluginId,
                    scriptCode = scriptCode,
                    userVariables = userVariables,
                    codeBundle = codeBundle,
                ).pinned.firstOrNull()
            }
            if (firstTag != null) {
                recommendPlaylists = safeHomeCall(persistentListOf()) {
                    catalogDelegate.getRecommendSheetsByTag(
                        pluginId = pluginId,
                        serverId = serverId,
                        scriptCode = scriptCode,
                        userVariables = userVariables,
                        tag = firstTag,
                        page = 1,
                        codeBundle = codeBundle,
                    ).items
                }
            }
        }
        return recommendPlaylists
    }

    private suspend fun fetchTopListsSafe(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        capabilities: SourceCapabilities,
        codeBundle: PluginCodeBundle?,
    ): ImmutableList<PluginTopListGroup> {
        if (!capabilities.supportsTopLists) return persistentListOf()
        return safeHomeCall(persistentListOf()) {
            catalogDelegate.getTopLists(
                pluginId = pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = userVariables,
                codeBundle = codeBundle,
            )
        }
    }

    private fun buildDailyHeroItems(dailyPlaylists: List<Playlist>): List<PluginShelfItem> =
        dailyPlaylists.take(HERO_CARD_LIMIT).map { sheet ->
            PluginShelfItem.PlaylistItem(
                playlist = sheet,
                eyebrow = null,
                subtitleOverride = sheet.comment?.takeIf { it.isNotBlank() }
                    ?: sheet.owner?.takeIf { it.isNotBlank() },
            )
        }

    private fun buildDefaultHeroAndSections(
        dailyPlaylists: ImmutableList<Playlist>,
        recommendPlaylists: ImmutableList<Playlist>,
        topListGroups: ImmutableList<PluginTopListGroup>,
        recommendPodcasts: ImmutableList<Podcast>,
    ): Pair<ArrayList<PluginShelfItem>, ArrayList<PluginHomeShelfSection>> {
        val isZh = invoker.currentLanguage().startsWith("zh", ignoreCase = true)
        val heroItems = ArrayList<PluginShelfItem>()
        val sections = ArrayList<PluginHomeShelfSection>()
        val dailyPlaylistIds = HashSet<String>()

        if (dailyPlaylists.isNotEmpty()) {
            dailyPlaylists.forEach { dailyPlaylistIds.add(it.id) }
            heroItems.addAll(buildDailyHeroItems(dailyPlaylists))
            sections.add(
                PluginHomeShelfSection(
                    id = "plugin_daily_playlists",
                    title = if (isZh) "每日推荐歌单" else "Daily Recommended Playlists",
                    items = dailyPlaylists.take(SHELF_ITEM_LIMIT).map { sheet ->
                        PluginShelfItem.PlaylistItem(
                            playlist = sheet,
                            subtitleOverride = sheet.comment?.takeIf { it.isNotBlank() }
                                ?: sheet.owner?.takeIf { it.isNotBlank() },
                        )
                    }.toImmutableList(),
                ),
            )
        }

        val dedupedRecommend = recommendPlaylists.filter { it.id !in dailyPlaylistIds }
        if (dedupedRecommend.isNotEmpty()) {
            val remainingHeroSlots = (HERO_CARD_LIMIT - heroItems.size).coerceAtLeast(0)
            if (remainingHeroSlots > 0) {
                for (sheet in dedupedRecommend.take(remainingHeroSlots)) {
                    heroItems.add(
                        PluginShelfItem.PlaylistItem(
                            playlist = sheet,
                            eyebrow = if (isZh) "精选推荐" else "Featured",
                            subtitleOverride = sheet.comment?.takeIf { it.isNotBlank() }
                                ?: sheet.owner?.takeIf { it.isNotBlank() },
                        ),
                    )
                }
            }
            sections.add(
                PluginHomeShelfSection(
                    id = "plugin_recommend_sheets",
                    title = if (isZh) "推荐歌单" else "Recommended Playlists",
                    items = dedupedRecommend.take(SHELF_ITEM_LIMIT).map { sheet ->
                        PluginShelfItem.PlaylistItem(
                            playlist = sheet,
                            subtitleOverride = sheet.owner?.takeIf { it.isNotBlank() },
                        )
                    }.toImmutableList(),
                ),
            )
        } else if (heroItems.isEmpty() && topListGroups.isNotEmpty()) {
            for (chart in topListGroups.first().items.take(HERO_CARD_LIMIT)) {
                heroItems.add(
                    PluginShelfItem.PlaylistItem(
                        playlist = chart,
                        eyebrow = topListGroups.first().title,
                        subtitleOverride = chart.comment?.takeIf { it.isNotBlank() },
                    ),
                )
            }
        }

        topListGroups.forEachIndexed { idx, group ->
            val items = group.items.take(SHELF_ITEM_LIMIT)
            if (items.isNotEmpty()) {
                sections.add(
                    PluginHomeShelfSection(
                        id = "plugin_toplist_$idx",
                        title = group.title,
                        items = items.map { chart ->
                            PluginShelfItem.PlaylistItem(
                                playlist = chart,
                                subtitleOverride = chart.comment?.takeIf { it.isNotBlank() },
                            )
                        }.toImmutableList(),
                    ),
                )
            }
        }

        if (recommendPodcasts.isNotEmpty()) {
            sections.add(
                PluginHomeShelfSection(
                    id = "plugin_recommend_podcasts",
                    title = if (isZh) "推荐播客" else "Recommended Podcasts",
                    items = recommendPodcasts.take(SHELF_ITEM_LIMIT).map { podcast ->
                        PluginShelfItem.PodcastItem(
                            podcast = podcast,
                            subtitleOverride = podcast.host.takeIf { it.isNotBlank() }
                                ?: podcast.category.takeIf { it.isNotBlank() },
                        )
                    }.toImmutableList(),
                ),
            )
        }

        return heroItems to sections
    }

    private suspend fun fetchCustomHomeSections(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        allowOpaqueCoverArtId: Boolean = false,
        codeBundle: PluginCodeBundle? = null,
    ): CustomHomeSectionsPayload {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_HOME_SECTIONS,
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
        val replaceDefault = obj?.bool("replaceDefault") ?: false
        val rawSections = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["sections"] as? JsonArray) ?: (raw["data"] as? JsonArray)
            else -> null
        } ?: JsonArray(emptyList())

        val heroItems = (obj?.get("heroItems") as? JsonArray)?.mapNotNull { elem ->
            val itemObj = elem as? JsonObject ?: return@mapNotNull null
            val itemType = PluginItemType.fromWireValue(itemObj.str("itemType") ?: itemObj.str("type"))
                ?: PluginItemType.PLAYLIST
            mapHomeShelfItem(serverId = serverId, itemObj = itemObj, defaultType = itemType)
        }.orEmpty()

        val sections = ArrayList<PluginHomeShelfSection>(rawSections.size)
        for ((idx, secElem) in rawSections.withIndex()) {
            val secObj = secElem as? JsonObject ?: continue
            val secId = secObj.str("id")?.trim()?.takeIf { it.isNotEmpty() } ?: "plugin_custom_home_$idx"
            val secTitle = secObj.str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val secSubtitle = secObj.str("subtitle")?.trim()?.takeIf { it.isNotEmpty() }
            val sectionItemType = PluginItemType.fromWireValue(secObj.str("itemType")) ?: PluginItemType.PLAYLIST
            val itemsArr = (secObj["items"] as? JsonArray) ?: (secObj["data"] as? JsonArray) ?: continue
            val shelfItems = itemsArr.take(SHELF_ITEM_LIMIT).mapNotNull { itemElem ->
                val itemObj = itemElem as? JsonObject ?: return@mapNotNull null
                val resolvedType = PluginItemType.fromWireValue(itemObj.str("itemType") ?: itemObj.str("type")) ?: sectionItemType
                mapHomeShelfItem(serverId = serverId, itemObj = itemObj, defaultType = resolvedType)
            }
            if (shelfItems.isNotEmpty()) {
                val seeAllTargetId = PluginHomeSectionHintParser.parseSeeAllTargetId(secObj)
                sections.add(
                    PluginHomeShelfSection(
                        id = secId,
                        title = secTitle,
                        items = shelfItems.toImmutableList(),
                        subtitle = secSubtitle,
                        displayStyle = PluginHomeSectionHintParser.parseDisplayStyle(secObj),
                        attribution = PluginHomeSectionHintParser.parseAttribution(secObj, allowOpaqueCoverArtId),
                        hasMore = PluginHomeSectionHintParser.parseHasMore(secObj, seeAllTargetId),
                        seeAllTargetId = seeAllTargetId,
                    ),
                )
            }
        }
        return CustomHomeSectionsPayload(
            replaceDefault = replaceDefault,
            heroItems = heroItems,
            sections = sections,
        )
    }

    private fun mapHomeShelfItem(
        serverId: ServerId,
        itemObj: JsonObject,
        defaultType: PluginItemType,
    ): PluginShelfItem? {
        val eyebrow = itemObj.str("eyebrow")?.trim()?.takeIf { it.isNotEmpty() }
        val subtitleOverride = itemObj.str("subtitleOverride")?.trim()?.takeIf { it.isNotEmpty() }
        val explicit = PluginHomeSectionHintParser.parseItemExplicit(itemObj)
        return when (defaultType) {
            PluginItemType.PLAYLIST -> mapper.mapPlaylist(serverId, itemObj)?.let { playlist ->
                PluginShelfItem.PlaylistItem(
                    playlist = playlist,
                    eyebrow = eyebrow,
                    subtitleOverride = subtitleOverride ?: playlist.comment?.takeIf { it.isNotBlank() } ?: playlist.owner?.takeIf { it.isNotBlank() },
                    isExplicit = explicit,
                )
            }
            PluginItemType.ALBUM -> mapper.mapAlbum(serverId, itemObj)?.let { album ->
                PluginShelfItem.AlbumItem(album = album, eyebrow = eyebrow, isExplicit = explicit)
            }
            PluginItemType.PODCAST -> mapper.mapPodcast(serverId, itemObj)?.let { podcast ->
                PluginShelfItem.PodcastItem(
                    podcast = podcast,
                    eyebrow = eyebrow,
                    subtitleOverride = subtitleOverride ?: podcast.host.takeIf { it.isNotBlank() } ?: podcast.category.takeIf { it.isNotBlank() },
                    isExplicit = explicit,
                )
            }
            PluginItemType.SONG -> mapper.mapSong(serverId, itemObj)?.let { song ->
                PluginShelfItem.SongItem(
                    song = song, eyebrow = eyebrow,
                    subtitleOverride = subtitleOverride ?: song.displayArtist.takeIf { it.isNotBlank() },
                    isExplicit = PluginHomeSectionHintParser.parseItemExplicit(itemObj, fallback = song.isExplicit),
                )
            }
            PluginItemType.PODCAST_EPISODE -> mapper.mapPodcastEpisode(serverId, itemObj)?.let { episode ->
                PluginShelfItem.SongItem(
                    song = episode,
                    eyebrow = eyebrow,
                    subtitleOverride = subtitleOverride ?: episode.albumTitle?.takeIf { it.isNotBlank() } ?: episode.displayArtist.takeIf { it.isNotBlank() },
                    isExplicit = PluginHomeSectionHintParser.parseItemExplicit(itemObj, fallback = episode.isExplicit),
                )
            }
            PluginItemType.ARTIST -> mapper.mapArtist(serverId, itemObj)?.let { artist ->
                PluginShelfItem.ArtistItem(artist = artist, eyebrow = eyebrow, subtitleOverride = subtitleOverride, isExplicit = explicit)
            }
        }
    }

    private suspend inline fun <T> safeHomeCall(defaultValue: T, block: () -> T): T =
        try {
            block()
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            defaultValue
        }

    private companion object {
        const val HERO_CARD_LIMIT: Int = 6
        const val SHELF_ITEM_LIMIT: Int = 20
    }
}
