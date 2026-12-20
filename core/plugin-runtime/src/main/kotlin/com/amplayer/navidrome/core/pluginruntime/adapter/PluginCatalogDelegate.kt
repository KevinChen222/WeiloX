package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistBiographySanitizer
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginScriptException
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginArtistInfo
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginRecommendTag
import com.amplayer.navidrome.core.source.PluginRecommendTagGroup
import com.amplayer.navidrome.core.source.PluginRecommendTagGroups
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShareLinkResult
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.PluginTopListGroup
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * Handles catalog search, search suggestions, album/playlist/toplist/artist detail pages
 * (including concurrent page-1 `getArtistDetail`), recommend tags/sheets, and share-link imports.
 */
internal class PluginCatalogDelegate(
    private val invoker: PluginMethodInvoker,
    private val mapper: PluginEntityMapper,
    private val payloadCodec: PluginPayloadCodec,
) {
    suspend fun search(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        query: String,
        type: PluginSearchType,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginSearchResult {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.SEARCH,
            args = buildJsonArray {
                add(JsonPrimitive(query))
                add(JsonPrimitive(safePage))
                add(JsonPrimitive(type.musicFreeKey))
            },
            codeBundle = codeBundle,
        )
        return mapSearchResult(
            serverId = serverId,
            query = query,
            itemType = when (type) {
                PluginSearchType.SONG -> PluginItemType.SONG
                PluginSearchType.ALBUM -> PluginItemType.ALBUM
                PluginSearchType.ARTIST -> PluginItemType.ARTIST
                PluginSearchType.PLAYLIST -> PluginItemType.PLAYLIST
                PluginSearchType.PODCAST -> PluginItemType.PODCAST
                PluginSearchType.PODCAST_EPISODE -> PluginItemType.PODCAST_EPISODE
            },
            resultType = type,
            safePage = safePage,
            raw = raw,
        )
    }

    suspend fun searchCustomTab(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        tab: PluginCustomSearchTab,
        query: String,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginSearchResult {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.SEARCH,
            args = buildJsonArray {
                add(JsonPrimitive(query))
                add(JsonPrimitive(safePage))
                add(JsonPrimitive(tab.id))
            },
            codeBundle = codeBundle,
        )
        return mapSearchResult(
            serverId = serverId,
            query = query,
            itemType = tab.itemType,
            resultType = tab.itemType.toSearchType(),
            safePage = safePage,
            raw = raw,
        )
    }

    suspend fun getSearchSuggestions(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        query: String,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return persistentListOf()
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_SEARCH_SUGGESTIONS,
            args = buildJsonArray { add(JsonPrimitive(trimmed)) },
            codeBundle = codeBundle,
        )
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["data"] as? JsonArray)
                ?: (raw["suggestions"] as? JsonArray)
                ?: (raw["items"] as? JsonArray)
            else -> null
        } ?: return persistentListOf()
        val out = LinkedHashSet<String>()
        for (elem in arr) {
            val candidate = when (elem) {
                is JsonPrimitive -> elem.contentOrNull
                is JsonObject -> elem.str("keyword") ?: elem.str("text") ?: elem.str("title") ?: elem.str("name")
                else -> null
            }?.trim()
            if (!candidate.isNullOrEmpty() && candidate != "null" && candidate != "undefined") {
                out.add(candidate)
                if (out.size >= MAX_SEARCH_SUGGESTIONS) break
            }
        }
        return out.toImmutableList()
    }

    suspend fun getAlbumInfo(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        album: Album,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginAlbumDetail {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_ALBUM_INFO,
            args = buildJsonArray {
                add(payloadCodec.restoreAlbumPayload(album))
                add(JsonPrimitive(safePage))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: return PluginAlbumDetail(
                album = album,
                page = PluginCatalogPage(page = safePage, isEnd = true),
                songsIsEnd = true,
                songsNextPage = null,
            )
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val trackArray = (obj["musicList"] as? JsonArray) ?: (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        val updatedAlbum = (obj["albumItem"] as? JsonObject)?.let { mapper.mapAlbum(serverId, it, fallback = album) } ?: album
        val songs = trackArray.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let {
                mapper.mapSong(
                    serverId = serverId,
                    raw = it,
                    defaultAlbum = updatedAlbum,
                    defaultTrackNumber = if (safePage == 1) idx + 1 else null,
                )
            }
        }
        val songsIsEnd = declaredIsEnd || songs.isEmpty()
        val songsNextPage = if (songsIsEnd) null else safePage + 1
        val declaredTotal = (obj.int("total") ?: obj.int("worksNum") ?: obj.int("songCount") ?: 0).coerceAtLeast(0)
        return PluginAlbumDetail(
            album = updatedAlbum.copy(songCount = maxOf(updatedAlbum.songCount, declaredTotal, songs.size)),
            page = PluginCatalogPage(items = songs.toImmutableList(), page = safePage, isEnd = songsIsEnd),
            songsIsEnd = songsIsEnd,
            songsNextPage = songsNextPage,
        )
    }

    suspend fun getMusicSheetInfo(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginPlaylistDetail {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_MUSIC_SHEET_INFO,
            args = buildJsonArray {
                add(payloadCodec.restorePlaylistPayload(playlist))
                add(JsonPrimitive(safePage))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: return PluginPlaylistDetail(
                playlist = playlist,
                page = PluginCatalogPage(page = safePage, isEnd = true),
                songsIsEnd = true,
                songsNextPage = null,
            )
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val trackArray = (obj["musicList"] as? JsonArray) ?: (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        val updatedPlaylist = (obj["sheetItem"] as? JsonObject)?.let {
            mapper.mapPlaylist(
                serverId = serverId,
                raw = it,
                isTopList = playlist.isSmart,
                isReadOnly = playlist.isReadOnly,
                fallback = playlist,
            )
        } ?: playlist
        val songs = trackArray.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let {
                mapper.mapSong(
                    serverId = serverId,
                    raw = it,
                    defaultTrackNumber = if (safePage == 1) idx + 1 else null,
                )
            }
        }
        val songsIsEnd = declaredIsEnd || songs.isEmpty()
        val songsNextPage = if (songsIsEnd) null else safePage + 1
        val declaredTotal = (obj.int("total") ?: obj.int("worksNum") ?: obj.int("songCount") ?: 0).coerceAtLeast(0)
        return PluginPlaylistDetail(
            playlist = updatedPlaylist.copy(songCount = maxOf(updatedPlaylist.songCount, declaredTotal, songs.size)),
            page = PluginCatalogPage(items = songs.toImmutableList(), page = safePage, isEnd = songsIsEnd),
            songsIsEnd = songsIsEnd,
            songsNextPage = songsNextPage,
        )
    }

    suspend fun getTopLists(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<PluginTopListGroup> {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_TOP_LISTS,
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val groupsArr = raw as? JsonArray ?: return persistentListOf()
        val groups = ArrayList<PluginTopListGroup>()
        val isZh = invoker.currentLanguage().startsWith("zh", ignoreCase = true)
        for (entry in groupsArr) {
            val gObj = entry as? JsonObject ?: continue
            val title = gObj.str("title")?.takeIf { it.isNotBlank() } ?: if (isZh) "排行榜" else "Charts"
            val itemsArr = (gObj["data"] as? JsonArray) ?: continue
            val playlists = itemsArr.mapNotNull { elem ->
                (elem as? JsonObject)?.let { mapper.mapPlaylist(serverId, it, isTopList = true) }
            }
            if (playlists.isNotEmpty()) {
                groups.add(PluginTopListGroup(title = title, items = playlists.toImmutableList()))
            }
        }
        return groups.toImmutableList()
    }

    suspend fun getTopListDetail(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        topList: Playlist,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginPlaylistDetail {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_TOP_LIST_DETAIL,
            args = buildJsonArray {
                add(payloadCodec.restorePlaylistPayload(topList))
                add(JsonPrimitive(safePage))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: return PluginPlaylistDetail(
                playlist = topList,
                page = PluginCatalogPage(page = safePage, isEnd = true),
                songsIsEnd = true,
                songsNextPage = null,
            )
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val trackArray = (obj["musicList"] as? JsonArray) ?: (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        val updated = (obj["topListItem"] as? JsonObject)?.let {
            mapper.mapPlaylist(serverId, it, isTopList = true, fallback = topList)
        } ?: topList
        val songs = trackArray.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let {
                mapper.mapSong(
                    serverId = serverId,
                    raw = it,
                    defaultTrackNumber = if (safePage == 1) idx + 1 else null,
                )
            }
        }
        val songsIsEnd = declaredIsEnd || songs.isEmpty()
        val songsNextPage = if (songsIsEnd) null else safePage + 1
        val declaredTotal = (obj.int("total") ?: obj.int("worksNum") ?: obj.int("songCount") ?: 0).coerceAtLeast(0)
        return PluginPlaylistDetail(
            playlist = updated.copy(songCount = maxOf(updated.songCount, declaredTotal, songs.size)),
            page = PluginCatalogPage(items = songs.toImmutableList(), page = safePage, isEnd = songsIsEnd),
            songsIsEnd = songsIsEnd,
            songsNextPage = songsNextPage,
        )
    }

    private data class ArtistWorksFetchResult(
        val searchResult: PluginSearchResult,
        val updatedArtist: Artist? = null,
    )

    private suspend fun fetchArtistWorks(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        type: PluginSearchType,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): ArtistWorksFetchResult {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_ARTIST_WORKS,
            args = buildJsonArray {
                add(payloadCodec.restoreArtistPayload(artist))
                add(JsonPrimitive(safePage))
                add(JsonPrimitive(type.musicFreeKey))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: return ArtistWorksFetchResult(
                searchResult = PluginSearchResult(query = artist.name, type = type, page = safePage, isEnd = true),
            )
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val dataArray = (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        val updatedArtist = ((obj["artistItem"] as? JsonObject) ?: (obj["artist"] as? JsonObject))?.let {
            mapper.mapArtist(serverId = serverId, raw = it, fallback = artist)
        }
        val searchResult = when (type) {
            PluginSearchType.ALBUM -> {
                val mappedAlbums = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapAlbum(serverId, item) } }
                PluginSearchResult(
                    query = artist.name,
                    type = type,
                    page = safePage,
                    isEnd = declaredIsEnd || mappedAlbums.isEmpty(),
                    albums = mappedAlbums.toImmutableList(),
                )
            }
            else -> {
                val mappedSongs = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapSong(serverId, item) } }
                PluginSearchResult(
                    query = artist.name,
                    type = PluginSearchType.SONG,
                    page = safePage,
                    isEnd = declaredIsEnd || mappedSongs.isEmpty(),
                    songs = mappedSongs.toImmutableList(),
                )
            }
        }
        return ArtistWorksFetchResult(
            searchResult = searchResult,
            updatedArtist = updatedArtist,
        )
    }

    suspend fun getArtistWorks(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        type: PluginSearchType,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginSearchResult = fetchArtistWorks(
        pluginId = pluginId,
        serverId = serverId,
        scriptCode = scriptCode,
        userVariables = userVariables,
        artist = artist,
        type = type,
        page = page,
        codeBundle = codeBundle,
    ).searchResult

    suspend fun getArtistAlbums(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Album> {
        val safePage = page.coerceAtLeast(1)
        val result = getArtistWorks(
            pluginId = pluginId,
            serverId = serverId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            artist = artist,
            type = PluginSearchType.ALBUM,
            page = safePage,
            codeBundle = codeBundle,
        )
        return PluginCatalogPage(items = result.albums, page = safePage, isEnd = result.isEnd)
    }

    suspend fun getArtistSongs(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Song> {
        val safePage = page.coerceAtLeast(1)
        val result = getArtistWorks(
            pluginId = pluginId,
            serverId = serverId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            artist = artist,
            type = PluginSearchType.SONG,
            page = safePage,
            codeBundle = codeBundle,
        )
        return PluginCatalogPage(items = result.songs, page = safePage, isEnd = result.isEnd)
    }

    suspend fun getArtistDetail(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginArtistDetail = coroutineScope {
        val safePage = page.coerceAtLeast(1)
        val (songsOutcome, albumsOutcome) = if (safePage == 1) {
            val songsDeferred = async {
                safeCatalogCall(
                    defaultPage = ArtistWorksFetchResult(
                        searchResult = PluginSearchResult(query = artist.name, type = PluginSearchType.SONG, page = 1, isEnd = true),
                    ),
                ) {
                    fetchArtistWorks(
                        pluginId = pluginId,
                        serverId = serverId,
                        scriptCode = scriptCode,
                        userVariables = userVariables,
                        artist = artist,
                        type = PluginSearchType.SONG,
                        page = 1,
                        codeBundle = codeBundle,
                    )
                }
            }
            val albumsDeferred = async {
                safeCatalogCall(
                    defaultPage = ArtistWorksFetchResult(
                        searchResult = PluginSearchResult(query = artist.name, type = PluginSearchType.ALBUM, page = 1, isEnd = true),
                    ),
                ) {
                    fetchArtistWorks(
                        pluginId = pluginId,
                        serverId = serverId,
                        scriptCode = scriptCode,
                        userVariables = userVariables,
                        artist = artist,
                        type = PluginSearchType.ALBUM,
                        page = 1,
                        codeBundle = codeBundle,
                    )
                }
            }
            songsDeferred.await() to albumsDeferred.await()
        } else {
            val songs = safeCatalogCall(
                defaultPage = ArtistWorksFetchResult(
                    searchResult = PluginSearchResult(query = artist.name, type = PluginSearchType.SONG, page = safePage, isEnd = true),
                ),
            ) {
                fetchArtistWorks(
                    pluginId = pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = userVariables,
                    artist = artist,
                    type = PluginSearchType.SONG,
                    page = safePage,
                    codeBundle = codeBundle,
                )
            }
            songs to ArtistWorksFetchResult(
                searchResult = PluginSearchResult(query = artist.name, type = PluginSearchType.ALBUM, page = 1, isEnd = true),
            )
        }
        val songsPage = PluginCatalogPage(
            items = songsOutcome.searchResult.songs,
            page = songsOutcome.searchResult.page,
            isEnd = songsOutcome.searchResult.isEnd,
        )
        val albumsPage = PluginCatalogPage(
            items = albumsOutcome.searchResult.albums,
            page = albumsOutcome.searchResult.page,
            isEnd = albumsOutcome.searchResult.isEnd,
        )
        val hydratedArtist = listOfNotNull(songsOutcome.updatedArtist, albumsOutcome.updatedArtist)
            .fold(artist) { acc, candidate -> mergeHydratedArtist(acc, candidate) }
        val albumsIsEnd = albumsPage.isEnd
        val songsIsEnd = songsPage.isEnd
        PluginArtistDetail(
            artist = hydratedArtist,
            songs = songsPage,
            albums = albumsPage,
            albumsIsEnd = albumsIsEnd,
            songsIsEnd = songsIsEnd,
            albumsNextPage = if (albumsIsEnd) null else albumsPage.page + 1,
            songsNextPage = if (songsIsEnd) null else songsPage.page + 1,
        )
    }

    private fun mergeHydratedArtist(base: Artist, incoming: Artist): Artist {
        val artwork = incoming.coverArtId?.takeUnless(String::isBlank)
            ?: incoming.artistImageUrl?.takeUnless(String::isBlank)
            ?: base.coverArtId?.takeUnless(String::isBlank)
            ?: base.artistImageUrl?.takeUnless(String::isBlank)
        val name = incoming.name.takeIf { it.isNotBlank() && it != base.id } ?: base.name
        val albumCount = if (incoming.albumCount > 0) incoming.albumCount else base.albumCount
        val payload = incoming.sourcePayloadJson?.takeUnless(String::isBlank) ?: base.sourcePayloadJson
        return base.copy(
            name = name,
            albumCount = albumCount,
            coverArtId = artwork,
            artistImageUrl = artwork,
            sourcePayloadJson = payload,
        )
    }

    suspend fun getArtistInfo(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        codeBundle: PluginCodeBundle? = null,
    ): PluginArtistInfo? {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_ARTIST_INFO,
            args = buildJsonArray {
                add(payloadCodec.restoreArtistPayload(artist))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject ?: return null
        val biography = (obj.str("biography") ?: obj.str("bio"))
            ?.let(ArtistBiographySanitizer::sanitize)
        val similarArtists = (obj["similarArtists"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapArtist(serverId, item) } }
            ?.distinctBy { it.id }
            .orEmpty()
            .toImmutableList()
        val musicBrainzId = obj.str("musicBrainzId")?.trim()?.takeIf { it.isNotEmpty() }
        val rawExternalUrl = obj.str("externalUrl") ?: obj.str("lastFmUrl")
        val externalUrl = PluginShareUrlExtractor.normalizeValidHttpShareUrl(rawExternalUrl)
        val nestedArtistObj = (obj["artistItem"] as? JsonObject) ?: (obj["artist"] as? JsonObject)
        val avatarUrl = mapper.extractArtistArtwork(obj)
            ?: nestedArtistObj?.let(mapper::extractArtistArtwork)
        val info = PluginArtistInfo(
            biography = biography,
            similarArtists = similarArtists,
            musicBrainzId = musicBrainzId,
            externalUrl = externalUrl,
            avatarUrl = avatarUrl,
        )
        return info.takeUnless { it.isEmpty }
    }

    suspend fun getRecommendSheetTags(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): PluginRecommendTagGroups {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_RECOMMEND_SHEET_TAGS,
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject ?: return PluginRecommendTagGroups()
        val pinned = (obj["pinned"] as? JsonArray)
            ?.mapNotNull { parseRecommendTag(it as? JsonObject) }
            .orEmpty()
            .toImmutableList()
        val groups = (obj["data"] as? JsonArray)
            ?.mapNotNull { elem ->
                val g = elem as? JsonObject ?: return@mapNotNull null
                val title = g.str("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val tags = (g["data"] as? JsonArray)
                    ?.mapNotNull { parseRecommendTag(it as? JsonObject) }
                    .orEmpty()
                if (tags.isEmpty()) null else PluginRecommendTagGroup(title = title, tags = tags.toImmutableList())
            }
            .orEmpty()
            .toImmutableList()
        return PluginRecommendTagGroups(pinned = pinned, groups = groups)
    }

    suspend fun getRecommendSheetsByTag(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        tag: PluginRecommendTag?,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Playlist> {
        val safePage = page.coerceAtLeast(1)
        val isZh = invoker.currentLanguage().startsWith("zh", ignoreCase = true)
        val tagArg: JsonElement = if (tag != null) {
            buildJsonObject {
                put("id", JsonPrimitive(tag.id))
                put("title", JsonPrimitive(tag.title))
            }
        } else {
            buildJsonObject {
                put("id", JsonPrimitive(""))
                put("title", JsonPrimitive(if (isZh) "默认" else "Default"))
            }
        }
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_RECOMMEND_SHEETS_BY_TAG,
            args = buildJsonArray {
                add(tagArg)
                add(JsonPrimitive(safePage))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject ?: return PluginCatalogPage(page = safePage, isEnd = true)
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val playlists = (obj["data"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapPlaylist(serverId, item) } }
            .orEmpty()
            .toImmutableList()
        return PluginCatalogPage(
            items = playlists,
            page = safePage,
            isEnd = declaredIsEnd || playlists.isEmpty(),
        )
    }

    suspend fun importMusicSheet(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        urlLike: String,
        codeBundle: PluginCodeBundle? = null,
    ): PlaylistWithSongs {
        val isZh = invoker.currentLanguage().startsWith("zh", ignoreCase = true)
        val fallbackPlaylistName = if (isZh) "导入歌单" else "Imported Playlist"
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.IMPORT_MUSIC_SHEET,
            args = buildJsonArray { add(JsonPrimitive(urlLike)) },
            codeBundle = codeBundle,
        )
        val songs: List<Song>
        val playlist: Playlist
        when (raw) {
            is JsonArray -> {
                songs = raw.mapIndexedNotNull { idx, elem ->
                    (elem as? JsonObject)?.let { mapper.mapSong(serverId, it, defaultTrackNumber = idx + 1) }
                }
                playlist = Playlist(
                    id = "import_${PluginPayloadCodec.sha256Hex(urlLike).take(12)}",
                    serverId = serverId,
                    name = fallbackPlaylistName,
                    songCount = songs.size,
                    coverArtId = songs.firstOrNull()?.coverArtId,
                    isReadOnly = true,
                )
            }
            is JsonObject -> {
                val trackArr = (raw["musicList"] as? JsonArray) ?: (raw["data"] as? JsonArray) ?: JsonArray(emptyList())
                songs = trackArr.mapIndexedNotNull { idx, elem ->
                    (elem as? JsonObject)?.let { mapper.mapSong(serverId, it, defaultTrackNumber = idx + 1) }
                }
                val sheetObj = raw["sheetItem"] as? JsonObject
                playlist = sheetObj?.let { mapper.mapPlaylist(serverId, it) }
                    ?: Playlist(
                        id = raw.str("id") ?: "import_${PluginPayloadCodec.sha256Hex(urlLike).take(12)}",
                        serverId = serverId,
                        name = raw.str("title") ?: raw.str("name") ?: fallbackPlaylistName,
                        songCount = songs.size,
                        coverArtId = PluginPayloadCodec.normalizeHttpUrl(raw.str("coverImg") ?: raw.str("artwork"))
                            ?: songs.firstOrNull()?.coverArtId,
                        isReadOnly = true,
                    )
            }
            else -> throw PluginScriptException("importMusicSheet returned empty result")
        }
        return PlaylistWithSongs(
            playlist = playlist.copy(songCount = maxOf(playlist.songCount, songs.size)),
            songs = songs.toImmutableList(),
        )
    }

    suspend fun importMusicItem(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        urlLike: String,
        codeBundle: PluginCodeBundle? = null,
    ): Song {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.IMPORT_MUSIC_ITEM,
            args = buildJsonArray { add(JsonPrimitive(urlLike)) },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: throw PluginScriptException("importMusicItem returned empty result")
        return mapper.mapSong(serverId, obj)
            ?: throw PluginScriptException("importMusicItem returned invalid track payload")
    }

    private fun mapSearchResult(
        serverId: ServerId,
        query: String,
        itemType: PluginItemType,
        resultType: PluginSearchType,
        safePage: Int,
        raw: JsonElement,
    ): PluginSearchResult {
        val obj = raw as? JsonObject
            ?: return PluginSearchResult(query = query, type = resultType, page = safePage, isEnd = true)
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val dataArray = (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        return when (itemType) {
            PluginItemType.SONG -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapSong(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = resultType,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    songs = mapped.toImmutableList(),
                )
            }
            PluginItemType.ALBUM -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapAlbum(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = resultType,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    albums = mapped.toImmutableList(),
                )
            }
            PluginItemType.ARTIST -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapArtist(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = resultType,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    artists = mapped.toImmutableList(),
                )
            }
            PluginItemType.PLAYLIST -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapPlaylist(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = resultType,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    playlists = mapped.toImmutableList(),
                )
            }
            PluginItemType.PODCAST -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapPodcast(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = resultType,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    podcasts = mapped.toImmutableList(),
                )
            }
            PluginItemType.PODCAST_EPISODE -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapPodcastEpisode(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = resultType,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    songs = mapped.toImmutableList(),
                )
            }
        }
    }

    private fun parseRecommendTag(obj: JsonObject?): PluginRecommendTag? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = obj.str("title")?.takeIf { it.isNotBlank() } ?: id
        return PluginRecommendTag(id = id, title = title)
    }

    suspend fun getShareLink(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        targetType: PluginShareTargetType,
        targetId: String,
        targetPayloadJson: String? = null,
        codeBundle: PluginCodeBundle? = null,
    ): PluginShareLinkResult? {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_SHARE_LINK,
            args = buildJsonArray {
                add(JsonPrimitive(targetType.wireKey))
                add(payloadCodec.restoreCollectionTargetPayload(targetId, targetPayloadJson))
            },
            codeBundle = codeBundle,
        )
        return when (raw) {
            is JsonPrimitive -> {
                if (!raw.isString) return null
                val validUrl = PluginShareUrlExtractor.normalizeValidHttpShareUrl(raw.contentOrNull)
                    ?: return null
                PluginShareLinkResult(url = validUrl)
            }
            is JsonObject -> {
                val rawUrl = raw.str("url")
                    ?: raw.str("shareUrl")
                    ?: raw.str("webUrl")
                    ?: raw.str("externalUrl")
                    ?: raw.str("shareLink")
                    ?: raw.str("link")
                val validUrl = PluginShareUrlExtractor.normalizeValidHttpShareUrl(rawUrl)
                    ?: return null
                PluginShareLinkResult(
                    url = validUrl,
                    title = raw.str("title")?.trim()?.takeIf { it.isNotEmpty() },
                    text = raw.str("text")?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
            else -> null
        }
    }

    private suspend inline fun <T> safeCatalogCall(defaultPage: T, block: () -> T): T =
        try {
            block()
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            defaultPage
        }

    private companion object {
        const val MAX_SEARCH_SUGGESTIONS: Int = 20
    }
}
