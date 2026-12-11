package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginScriptException
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrAuthSpec
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginRecommendTag
import com.amplayer.navidrome.core.source.PluginRecommendTagGroup
import com.amplayer.navidrome.core.source.PluginRecommendTagGroups
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginTopListGroup
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginWebAuthSpec
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Adapter executing MusicFree `IPluginDefine` CommonJS scripts inside [PluginJsEngine],
 * mapping results into WeiloX domain models while losslessly preserving all plugin-private
 * properties in `sourcePayloadJson`.
 */
class MusicFreePluginAdapter(
    private val jsEngine: PluginJsEngine,
    private val limits: PluginWatchdogLimits = PluginWatchdogLimits(),
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Inspects a candidate plugin script (MusicFree primary source OR LX Music v2.0+ enhancer)
     * inside the sandbox and produces a [PluginPreviewInfo] for user confirmation.
     */
    suspend fun inspectScript(
        sourceCode: String,
        srcUrl: String? = null,
        existingPluginIds: Set<String> = emptySet(),
    ): PluginPreviewInfo {
        val trimmedCode = sourceCode.trim()
        require(trimmedCode.isNotEmpty()) { "Plugin source code is empty" }
        val sha256 = sha256Hex(trimmedCode)
        val lxHeader = LxEnhancerAdapter.parseHeader(trimmedCode)

        val evalResult = jsEngine.evaluate(
            PluginJsEvalRequest(
                pluginId = "inspect_${sha256.take(10)}",
                mode = PluginEvalMode.INSPECT_PLUGIN,
                scriptCode = trimmedCode,
                lxScriptInfoJson = json.encodeToString(
                    buildJsonObject {
                        put("name", JsonPrimitive(lxHeader.name.orEmpty()))
                        put("description", JsonPrimitive(lxHeader.description.orEmpty()))
                        put("version", JsonPrimitive(lxHeader.version.orEmpty()))
                        put("author", JsonPrimitive(lxHeader.author.orEmpty()))
                        put("homepage", JsonPrimitive(lxHeader.homepage.orEmpty()))
                        put("rawScript", JsonPrimitive(trimmedCode))
                    },
                ),
                limits = limits,
            ),
        )
        if (!evalResult.ok || evalResult.resultJson.isNullOrBlank()) {
            throw PluginScriptException(
                message = evalResult.errorMessage ?: "Failed to inspect plugin script",
                errorCode = evalResult.errorCode,
            )
        }

        val root = json.parseToJsonElement(evalResult.resultJson).jsonObject
        val format = root.str("format") ?: "MUSICFREE"
        val extractedDomains = extractDeclaredDomains(trimmedCode, root)

        if (format == "LX_ENHANCER") {
            val name = lxHeader.name?.takeIf { it.isNotBlank() } ?: "LX Enhancer (${sha256.take(6)})"
            val pluginId = buildDeterministicPluginId(prefix = "lx", rawName = name)
            val inited = root["lxInited"] as? JsonObject
            val sourcesObj = inited?.get("sources") as? JsonObject
            val sourceKeys = LinkedHashSet<String>()
            val qualitiesMap = LinkedHashMap<String, ImmutableList<AudioQualityTier>>()
            if (sourcesObj != null) {
                for ((key, value) in sourcesObj) {
                    val normKey = key.trim().lowercase(Locale.ROOT)
                    if (normKey.isEmpty()) continue
                    sourceKeys.add(normKey)
                    val obj = value as? JsonObject
                    val rawQuals = (obj?.get("qualitys") as? JsonArray)
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                        .orEmpty()
                    val tiers = rawQuals.mapNotNull { AudioQualityTier.fromWireKey(it) }.distinct()
                    qualitiesMap[normKey] = tiers.toImmutableList()
                }
            }
            val lxInfo = PluginLxEnhancerInfo(
                pluginId = pluginId,
                name = name,
                version = lxHeader.version,
                author = lxHeader.author,
                description = lxHeader.description,
                srcUrl = srcUrl?.takeIf { it.isNotBlank() } ?: lxHeader.homepage,
                supportedSourceKeys = sourceKeys.toImmutableSet(),
                supportedQualitiesBySource = qualitiesMap.toImmutableMap(),
                enabled = true,
            )
            val warnings = buildList {
                if (root["hasRequestHandler"]?.jsonPrimitive?.booleanOrNull != true) {
                    add("脚本未注册 lx.on(EVENT_NAMES.request) 处理函数")
                }
            }.toImmutableList()

            return PluginPreviewInfo(
                pluginId = pluginId,
                name = name,
                author = lxHeader.author,
                version = lxHeader.version,
                description = lxHeader.description,
                srcUrl = srcUrl?.takeIf { it.isNotBlank() },
                kind = PluginKind.LX_ENHANCER,
                capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                    supportsSearch = false,
                    supportsHomeFeed = false,
                    supportsDownload = false,
                    supportsPreload = false,
                ),
                declaredDomains = extractedDomains.toImmutableList(),
                lxEnhancerInfo = lxInfo,
                sourceCode = trimmedCode,
                sha256Digest = sha256,
                warnings = warnings,
                replacesExistingPluginId = pluginId.takeIf { it in existingPluginIds },
            )
        }

        val platformName = root.str("platform")?.takeIf { it.isNotBlank() }
            ?: throw PluginScriptException("Plugin script must export a non-empty 'platform' name")
        val pluginId = buildDeterministicPluginId(prefix = "mf", rawName = platformName)
        val methods = (root["methods"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?.toSet()
            .orEmpty()

        val searchTypes = (root["supportedSearchType"] as? JsonArray)
            ?.mapNotNull { PluginSearchType.fromMusicFreeKey(it.jsonPrimitive.contentOrNull) }
            ?.toSet()
            .orEmpty()
            .ifEmpty {
                if ("search" in methods) setOf(PluginSearchType.SONG) else emptySet()
            }

        val authSpec = parseAuthSpec(root, methods)
        val requestPolicy = parseRequestPolicy(root["requestPolicy"] as? JsonObject)
        val cacheControl = root.str("cacheControl")
        val supportsStream = "getMediaSource" in methods
        val supportsTopLists = "getTopLists" in methods
        val supportsRecommend = "getRecommendSheetsByTag" in methods
        val baseCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsDownload = supportsStream,
            supportsStreamCache = supportsStream && !cacheControl.equals("no-store", ignoreCase = true),
            supportsPreload = supportsStream,
            supportsFullCatalogSync = false,
            supportsSearch = "search" in methods,
            supportsLyrics = "getLyric" in methods,
            supportsHomeFeed = supportsTopLists || supportsRecommend,
            supportsTopLists = supportsTopLists,
            supportsRecommendSheets = supportsRecommend,
            supportsImportLink = "importMusicSheet" in methods || "importMusicItem" in methods,
            supportsUserAuth = authSpec.hasAnyAuthMethod,
        )
        val capabilities = requestPolicy.applyTo(baseCapabilities).let { merged ->
            if (supportsStream) merged else merged.copy(supportsDownload = false, supportsPreload = false)
        }

        val warnings = buildList {
            if (!supportsStream) add("脚本未导出 getMediaSource，仅支持浏览或需配合 LX 增强器")
            if ("search" !in methods) add("脚本未导出 search 方法")
        }.toImmutableList()

        return PluginPreviewInfo(
            pluginId = pluginId,
            name = platformName,
            author = root.str("author"),
            version = root.str("version"),
            description = root.str("description"),
            srcUrl = srcUrl?.takeIf { it.isNotBlank() } ?: root.str("srcUrl"),
            kind = PluginKind.PRIMARY,
            capabilities = capabilities,
            supportedSearchTypes = searchTypes.toImmutableSet(),
            declaredDomains = extractedDomains.toImmutableList(),
            authSpec = authSpec,
            requestPolicy = requestPolicy,
            sourceCode = trimmedCode,
            sha256Digest = sha256,
            warnings = warnings,
            replacesExistingPluginId = pluginId.takeIf { it in existingPluginIds },
        )
    }

    suspend fun search(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        query: String,
        type: PluginSearchType,
        page: Int,
    ): PluginSearchResult {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "search",
            args = buildJsonArray {
                add(JsonPrimitive(query))
                add(JsonPrimitive(page.coerceAtLeast(1)))
                add(JsonPrimitive(type.musicFreeKey))
            },
        )
        val obj = raw as? JsonObject ?: return PluginSearchResult(query = query, type = type, page = page, isEnd = true)
        val isEnd = obj.bool("isEnd") ?: true
        val dataArray = (obj["data"] as? JsonArray) ?: JsonArray(emptyList())

        return when (type) {
            PluginSearchType.SONG -> PluginSearchResult(
                query = query,
                type = type,
                page = page,
                isEnd = isEnd,
                songs = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapSong(serverId, item) } }.toImmutableList(),
            )
            PluginSearchType.ALBUM -> PluginSearchResult(
                query = query,
                type = type,
                page = page,
                isEnd = isEnd,
                albums = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapAlbum(serverId, item) } }.toImmutableList(),
            )
            PluginSearchType.ARTIST -> PluginSearchResult(
                query = query,
                type = type,
                page = page,
                isEnd = isEnd,
                artists = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapArtist(serverId, item) } }.toImmutableList(),
            )
            PluginSearchType.PLAYLIST -> PluginSearchResult(
                query = query,
                type = type,
                page = page,
                isEnd = isEnd,
                playlists = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapPlaylist(serverId, item) } }.toImmutableList(),
            )
        }
    }

    suspend fun getMediaSource(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        song: Song,
        qualityTier: AudioQualityTier,
        cachePolicyDefault: StreamCachePolicy,
    ): ResolvedStreamMedia? {
        val itemJson = restoreSongPayload(song)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getMediaSource",
            args = buildJsonArray {
                add(itemJson)
                add(JsonPrimitive(qualityTier.musicFreeKey))
            },
        )
        val obj = raw as? JsonObject ?: return null
        val url = normalizeHttpUrl(obj.str("url")) ?: return null
        val headers = parseStringMap(obj["headers"] as? JsonObject)
        val isPreview = obj.bool("isPreview") ?: false
        val expiresInSec = obj.long("expiresInSec") ?: obj.long("expires")
        val expiresAtMs = if (expiresInSec != null && expiresInSec > 0L) {
            clockMs() + expiresInSec * 1_000L
        } else {
            clockMs() + DEFAULT_STREAM_TTL_MS
        }
        val actualQuality = AudioQualityTier.fromWireKey(obj.str("quality")) ?: qualityTier
        val mimeType = obj.str("mimeType") ?: obj.str("contentType")
        val effectiveCachePolicy = if (isPreview) StreamCachePolicy.NO_STORE else cachePolicyDefault

        return ResolvedStreamMedia(
            uri = url,
            headers = headers,
            expiresAtMs = expiresAtMs,
            actualQuality = actualQuality,
            isPreview = isPreview,
            cachePolicy = effectiveCachePolicy,
            mimeType = mimeType,
        )
    }

    suspend fun getLyric(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        song: Song,
        sourceLabel: String? = null,
    ): PluginRawLyrics? {
        val itemJson = restoreSongPayload(song)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getLyric",
            args = buildJsonArray { add(itemJson) },
        )
        val obj = raw as? JsonObject ?: return null
        val rawLrc = obj.str("rawLrc") ?: obj.str("lrc")
        val translation = obj.str("translation") ?: obj.str("tlyric")
        val rawYrc = obj.str("rawYrc") ?: obj.str("yrc")
        val result = PluginRawLyrics(
            rawLrc = rawLrc,
            translation = translation,
            rawYrc = rawYrc,
            sourceLabel = sourceLabel,
        )
        return result.takeUnless { it.isEmpty }
    }

    suspend fun getAlbumInfo(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        album: Album,
        page: Int,
    ): PluginAlbumDetail {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getAlbumInfo",
            args = buildJsonArray {
                add(restoreAlbumPayload(album))
                add(JsonPrimitive(page.coerceAtLeast(1)))
            },
        )
        val obj = raw as? JsonObject
            ?: return PluginAlbumDetail(album = album, page = PluginCatalogPage(page = page, isEnd = true))
        val isEnd = obj.bool("isEnd") ?: true
        val trackArray = (obj["musicList"] as? JsonArray) ?: (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        val updatedAlbum = (obj["albumItem"] as? JsonObject)?.let { mapAlbum(serverId, it, fallback = album) } ?: album
        val songs = trackArray.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let {
                mapSong(serverId, it, defaultAlbum = updatedAlbum, defaultTrackNumber = idx + 1)
            }
        }
        return PluginAlbumDetail(
            album = updatedAlbum.copy(songCount = maxOf(updatedAlbum.songCount, songs.size)),
            page = PluginCatalogPage(items = songs.toImmutableList(), page = page, isEnd = isEnd),
        )
    }

    suspend fun getMusicSheetInfo(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        page: Int,
    ): PluginPlaylistDetail {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getMusicSheetInfo",
            args = buildJsonArray {
                add(restorePlaylistPayload(playlist))
                add(JsonPrimitive(page.coerceAtLeast(1)))
            },
        )
        val obj = raw as? JsonObject
            ?: return PluginPlaylistDetail(playlist = playlist, page = PluginCatalogPage(page = page, isEnd = true))
        val isEnd = obj.bool("isEnd") ?: true
        val trackArray = (obj["musicList"] as? JsonArray) ?: (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        val updatedPlaylist = (obj["sheetItem"] as? JsonObject)?.let {
            mapPlaylist(serverId, it, isTopList = playlist.isSmart, fallback = playlist)
        } ?: playlist
        val songs = trackArray.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let { mapSong(serverId, it, defaultTrackNumber = idx + 1) }
        }
        return PluginPlaylistDetail(
            playlist = updatedPlaylist.copy(songCount = maxOf(updatedPlaylist.songCount, songs.size)),
            page = PluginCatalogPage(items = songs.toImmutableList(), page = page, isEnd = isEnd),
        )
    }

    suspend fun getTopLists(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
    ): ImmutableList<PluginTopListGroup> {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getTopLists",
            args = JsonArray(emptyList()),
        )
        val groupsArr = raw as? JsonArray ?: return persistentListOf()
        val groups = ArrayList<PluginTopListGroup>()
        for (entry in groupsArr) {
            val gObj = entry as? JsonObject ?: continue
            val title = gObj.str("title")?.takeIf { it.isNotBlank() } ?: "排行榜"
            val itemsArr = (gObj["data"] as? JsonArray) ?: continue
            val playlists = itemsArr.mapNotNull { elem ->
                (elem as? JsonObject)?.let { mapPlaylist(serverId, it, isTopList = true) }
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
    ): PluginPlaylistDetail {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getTopListDetail",
            args = buildJsonArray {
                add(restorePlaylistPayload(topList))
                add(JsonPrimitive(page.coerceAtLeast(1)))
            },
        )
        val obj = raw as? JsonObject
            ?: return PluginPlaylistDetail(playlist = topList, page = PluginCatalogPage(page = page, isEnd = true))
        val isEnd = obj.bool("isEnd") ?: true
        val trackArray = (obj["musicList"] as? JsonArray) ?: (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        val updated = (obj["topListItem"] as? JsonObject)?.let {
            mapPlaylist(serverId, it, isTopList = true, fallback = topList)
        } ?: topList
        val songs = trackArray.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let { mapSong(serverId, it, defaultTrackNumber = idx + 1) }
        }
        return PluginPlaylistDetail(
            playlist = updated.copy(songCount = maxOf(updated.songCount, songs.size)),
            page = PluginCatalogPage(items = songs.toImmutableList(), page = page, isEnd = isEnd),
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
    ): PluginSearchResult {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getArtistWorks",
            args = buildJsonArray {
                add(restoreArtistPayload(artist))
                add(JsonPrimitive(page.coerceAtLeast(1)))
                add(JsonPrimitive(type.musicFreeKey))
            },
        )
        val obj = raw as? JsonObject
            ?: return PluginSearchResult(query = artist.name, type = type, page = page, isEnd = true)
        val isEnd = obj.bool("isEnd") ?: true
        val dataArray = (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        return when (type) {
            PluginSearchType.ALBUM -> PluginSearchResult(
                query = artist.name,
                type = type,
                page = page,
                isEnd = isEnd,
                albums = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapAlbum(serverId, item) } }.toImmutableList(),
            )
            else -> PluginSearchResult(
                query = artist.name,
                type = PluginSearchType.SONG,
                page = page,
                isEnd = isEnd,
                songs = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapSong(serverId, item) } }.toImmutableList(),
            )
        }
    }

    suspend fun getArtistDetail(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        page: Int,
    ): PluginArtistDetail {
        val songsResult = runCatching {
            getArtistWorks(pluginId, serverId, scriptCode, userVariables, artist, PluginSearchType.SONG, page)
        }.getOrNull()
        val albumsResult = if (page == 1) {
            runCatching {
                getArtistWorks(pluginId, serverId, scriptCode, userVariables, artist, PluginSearchType.ALBUM, 1)
            }.getOrNull()
        } else {
            null
        }
        return PluginArtistDetail(
            artist = artist,
            songs = PluginCatalogPage(
                items = songsResult?.songs ?: persistentListOf(),
                page = page,
                isEnd = songsResult?.isEnd ?: true,
            ),
            albums = PluginCatalogPage(
                items = albumsResult?.albums ?: persistentListOf(),
                page = 1,
                isEnd = albumsResult?.isEnd ?: true,
            ),
        )
    }

    suspend fun getRecommendSheetTags(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
    ): PluginRecommendTagGroups {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getRecommendSheetTags",
            args = JsonArray(emptyList()),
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
    ): PluginCatalogPage<Playlist> {
        val tagArg: JsonElement = if (tag != null) {
            buildJsonObject {
                put("id", JsonPrimitive(tag.id))
                put("title", JsonPrimitive(tag.title))
            }
        } else {
            buildJsonObject {
                put("id", JsonPrimitive(""))
                put("title", JsonPrimitive("默认"))
            }
        }
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getRecommendSheetsByTag",
            args = buildJsonArray {
                add(tagArg)
                add(JsonPrimitive(page.coerceAtLeast(1)))
            },
        )
        val obj = raw as? JsonObject ?: return PluginCatalogPage(page = page, isEnd = true)
        val isEnd = obj.bool("isEnd") ?: true
        val playlists = (obj["data"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let { item -> mapPlaylist(serverId, item) } }
            .orEmpty()
            .toImmutableList()
        return PluginCatalogPage(items = playlists, page = page, isEnd = isEnd)
    }

    suspend fun importMusicSheet(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        urlLike: String,
    ): PlaylistWithSongs {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "importMusicSheet",
            args = buildJsonArray { add(JsonPrimitive(urlLike)) },
        )
        val songs: List<Song>
        val playlist: Playlist
        when (raw) {
            is JsonArray -> {
                songs = raw.mapIndexedNotNull { idx, elem ->
                    (elem as? JsonObject)?.let { mapSong(serverId, it, defaultTrackNumber = idx + 1) }
                }
                playlist = Playlist(
                    id = "import_${sha256Hex(urlLike).take(12)}",
                    serverId = serverId,
                    name = "导入歌单",
                    songCount = songs.size,
                    coverArtId = songs.firstOrNull()?.coverArtId,
                    isReadOnly = true,
                )
            }
            is JsonObject -> {
                val trackArr = (raw["musicList"] as? JsonArray) ?: (raw["data"] as? JsonArray) ?: JsonArray(emptyList())
                songs = trackArr.mapIndexedNotNull { idx, elem ->
                    (elem as? JsonObject)?.let { mapSong(serverId, it, defaultTrackNumber = idx + 1) }
                }
                val sheetObj = raw["sheetItem"] as? JsonObject
                playlist = sheetObj?.let { mapPlaylist(serverId, it) }
                    ?: Playlist(
                        id = raw.str("id") ?: "import_${sha256Hex(urlLike).take(12)}",
                        serverId = serverId,
                        name = raw.str("title") ?: raw.str("name") ?: "导入歌单",
                        songCount = songs.size,
                        coverArtId = normalizeHttpUrl(raw.str("coverImg") ?: raw.str("artwork")) ?: songs.firstOrNull()?.coverArtId,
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
    ): Song {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "importMusicItem",
            args = buildJsonArray { add(JsonPrimitive(urlLike)) },
        )
        val obj = raw as? JsonObject
            ?: throw PluginScriptException("importMusicItem returned empty result")
        return mapSong(serverId, obj)
            ?: throw PluginScriptException("importMusicItem returned invalid track payload")
    }

    /**
     * Synthesizes a native Listen Now Home feed (`heroItems` + `sections`) from standard MusicFree
     * `getRecommendSheetsByTag` and `getTopLists` hooks without changing Listen Now UI.
     */
    suspend fun loadHomeFeed(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        capabilities: SourceCapabilities,
    ): PluginHomeShelfFeed {
        var recommendPlaylists = if (capabilities.supportsRecommendSheets) {
            runCatching {
                getRecommendSheetsByTag(pluginId, serverId, scriptCode, userVariables, tag = null, page = 1).items
            }.getOrDefault(persistentListOf())
        } else {
            persistentListOf()
        }
        if (recommendPlaylists.isEmpty() && capabilities.supportsRecommendSheets) {
            val firstTag = runCatching {
                getRecommendSheetTags(pluginId, scriptCode, userVariables).pinned.firstOrNull()
            }.getOrNull()
            if (firstTag != null) {
                recommendPlaylists = runCatching {
                    getRecommendSheetsByTag(pluginId, serverId, scriptCode, userVariables, tag = firstTag, page = 1).items
                }.getOrDefault(persistentListOf())
            }
        }

        val topListGroups = if (capabilities.supportsTopLists) {
            runCatching {
                getTopLists(pluginId, serverId, scriptCode, userVariables)
            }.getOrDefault(persistentListOf())
        } else {
            persistentListOf()
        }

        val heroItems = ArrayList<PluginShelfItem>()
        val sections = ArrayList<PluginHomeShelfSection>()

        if (recommendPlaylists.isNotEmpty()) {
            val heroSlice = recommendPlaylists.take(HERO_CARD_LIMIT)
            for (sheet in heroSlice) {
                heroItems.add(
                    PluginShelfItem.PlaylistItem(
                        playlist = sheet,
                        eyebrow = "精选推荐",
                        subtitleOverride = sheet.comment?.takeIf { it.isNotBlank() }
                            ?: sheet.owner?.takeIf { it.isNotBlank() },
                    ),
                )
            }
            val shelfSheets = recommendPlaylists.take(SHELF_ITEM_LIMIT)
            sections.add(
                PluginHomeShelfSection(
                    id = "plugin_recommend_sheets",
                    title = "推荐歌单",
                    items = shelfSheets.map { sheet ->
                        PluginShelfItem.PlaylistItem(
                            playlist = sheet,
                            subtitleOverride = sheet.owner?.takeIf { it.isNotBlank() },
                        )
                    }.toImmutableList(),
                ),
            )
        } else if (topListGroups.isNotEmpty()) {
            val heroCharts = topListGroups.first().items.take(HERO_CARD_LIMIT)
            for (chart in heroCharts) {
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

        return PluginHomeShelfFeed(
            heroItems = heroItems.toImmutableList(),
            sections = sections.toImmutableList(),
        )
    }

    fun resolveArtwork(coverArtId: String): ResolvedArtworkMedia? {
        val url = normalizeHttpUrl(coverArtId) ?: return null
        return ResolvedArtworkMedia(url = url)
    }

    suspend fun callMethod(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        methodPath: String,
        args: JsonArray,
    ): JsonElement {
        val varsJson = json.encodeToString(userVariables)
        val eval = jsEngine.evaluate(
            PluginJsEvalRequest(
                pluginId = pluginId,
                mode = PluginEvalMode.CALL_MUSICFREE_METHOD,
                scriptCode = scriptCode,
                methodPath = methodPath,
                argsJson = json.encodeToString(JsonArray.serializer(), args),
                userVariablesJson = varsJson,
                limits = limits,
            ),
        )
        if (!eval.ok) {
            throw PluginScriptException(
                message = eval.errorMessage ?: "Plugin method '$methodPath' failed",
                errorCode = eval.errorCode,
            )
        }
        val rawText = eval.resultJson?.takeIf { it.isNotBlank() } ?: return JsonNull
        return runCatching { json.parseToJsonElement(rawText) }.getOrDefault(JsonNull)
    }

    private fun parseAuthSpec(root: JsonObject, methods: Set<String>): PluginAuthSpec {
        val userVars = (root["userVariables"] as? JsonArray)?.mapNotNull { elem ->
            val o = elem as? JsonObject ?: return@mapNotNull null
            val key = o.str("key")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val name = o.str("name")?.takeIf { it.isNotBlank() } ?: key
            PluginUserVariableSpec(
                key = key,
                name = name,
                hint = o.str("hint"),
                secret = o.bool("secret") ?: false,
            )
        }.orEmpty().toImmutableList()

        val webAuth = (root["webAuth"] as? JsonObject)?.let { w ->
            val loginUrl = w.str("loginUrl")?.takeIf { it.isNotBlank() } ?: return@let null
            PluginWebAuthSpec(
                loginUrl = loginUrl,
                userAgent = w.str("userAgent"),
                cookieDomains = w.strList("cookieDomains").toImmutableList(),
                requiredCookies = w.strList("requiredCookies").toImmutableList(),
                captureCookies = w.strList("captureCookies").toImmutableList(),
                targetCookieVariable = w.str("targetCookieVariable"),
                hint = w.str("hint"),
            )
        }

        val qrAuth = (root["qrAuth"] as? JsonObject)?.let { q ->
            val interval = (q.long("pollIntervalMs") ?: PluginQrAuthSpec.DEFAULT_POLL_INTERVAL_MS)
                .coerceAtLeast(PluginQrAuthSpec.MIN_POLL_INTERVAL_MS)
            PluginQrAuthSpec(
                pollIntervalMs = interval,
                hint = q.str("hint"),
            )
        }

        return PluginAuthSpec(
            userVariables = userVars,
            webAuth = webAuth,
            qrAuth = qrAuth,
            supportsAuthStatus = "getAuthStatus" in methods,
            supportsLogout = "logout" in methods,
        )
    }

    private fun parseRequestPolicy(obj: JsonObject?): PluginRequestPolicy {
        if (obj == null) return PluginRequestPolicy.DEFAULT
        return PluginRequestPolicy.createClamped(
            maxConcurrentRequests = obj.int("maxConcurrentRequests"),
            minRequestIntervalMs = obj.long("minRequestIntervalMs"),
            respectRetryAfter = obj.bool("respectRetryAfter"),
            allowPreload = obj.bool("allowPreload"),
            allowDownload = obj.bool("allowDownload"),
        )
    }

    internal fun mapSong(
        serverId: ServerId,
        raw: JsonObject,
        defaultAlbum: Album? = null,
        defaultTrackNumber: Int? = null,
    ): Song? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: return null
        val artistName = (raw.str("artist") ?: raw.str("singer"))?.takeIf { it.isNotBlank() }
            ?: defaultAlbum?.displayArtist
            ?: "Unknown Artist"
        val artistId = raw.str("artistId") ?: defaultAlbum?.artistId
        val albumTitle = raw.str("album") ?: defaultAlbum?.title
        val albumId = raw.str("albumId") ?: defaultAlbum?.id
        val artwork = normalizeHttpUrl(raw.str("artwork") ?: raw.str("coverImg") ?: raw.str("picUrl"))
            ?: defaultAlbum?.coverArtId
        val rawDuration = raw.double("duration")
        val durationMs = when {
            rawDuration == null || rawDuration <= 0.0 -> 0L
            rawDuration > 36_000.0 -> rawDuration.roundToLong()
            else -> (rawDuration * 1_000.0).roundToLong()
        }
        val artists = if (!artistId.isNullOrBlank()) {
            persistentListOf(ArtistRef(id = artistId, name = artistName))
        } else {
            persistentListOf()
        }

        return Song(
            id = id,
            serverId = serverId,
            title = title,
            albumId = albumId,
            albumTitle = albumTitle,
            displayArtist = artistName,
            artistId = artistId,
            artists = artists,
            coverArtId = artwork,
            trackNumber = raw.int("trackNumber") ?: defaultTrackNumber,
            durationMs = durationMs.coerceAtLeast(0L),
            year = raw.int("year"),
            sourcePayloadJson = encodePayloadSafely(raw),
        )
    }

    internal fun mapAlbum(
        serverId: ServerId,
        raw: JsonObject,
        fallback: Album? = null,
    ): Album? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: fallback?.id ?: return null
        val title = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: fallback?.title ?: return null
        val artist = (raw.str("artist") ?: raw.str("singer"))?.takeIf { it.isNotBlank() }
            ?: fallback?.displayArtist
            ?: ""
        val artistId = raw.str("artistId") ?: fallback?.artistId
        val artwork = normalizeHttpUrl(raw.str("artwork") ?: raw.str("coverImg") ?: raw.str("picUrl"))
            ?: fallback?.coverArtId
        val year = raw.str("date")?.take(4)?.toIntOrNull() ?: raw.int("year") ?: fallback?.year
        val songCount = (raw.int("worksNum") ?: raw.int("songCount") ?: fallback?.songCount ?: 0).coerceAtLeast(0)

        return Album(
            id = id,
            serverId = serverId,
            title = title,
            displayArtist = artist,
            artistId = artistId,
            coverArtId = artwork,
            year = year,
            songCount = songCount,
            sourcePayloadJson = encodePayloadSafely(raw),
        )
    }

    internal fun mapArtist(
        serverId: ServerId,
        raw: JsonObject,
    ): Artist? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val name = (raw.str("name") ?: raw.str("title"))?.takeIf { it.isNotBlank() } ?: return null
        val artwork = normalizeHttpUrl(raw.str("avatar") ?: raw.str("artwork") ?: raw.str("picUrl"))
        val albumCount = (raw.int("worksNum") ?: raw.int("albumCount") ?: 0).coerceAtLeast(0)
        return Artist(
            id = id,
            serverId = serverId,
            name = name,
            albumCount = albumCount,
            coverArtId = artwork,
            artistImageUrl = artwork,
            sourcePayloadJson = encodePayloadSafely(raw),
        )
    }

    internal fun mapPlaylist(
        serverId: ServerId,
        raw: JsonObject,
        isTopList: Boolean = false,
        fallback: Playlist? = null,
    ): Playlist? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: fallback?.id ?: return null
        val name = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: fallback?.name ?: return null
        val artwork = normalizeHttpUrl(raw.str("coverImg") ?: raw.str("artwork") ?: raw.str("picUrl"))
            ?: fallback?.coverArtId
        val comment = raw.str("description") ?: fallback?.comment
        val owner = raw.str("artist") ?: raw.str("createUserName") ?: fallback?.owner
        val songCount = (raw.int("worksNum") ?: raw.int("songCount") ?: fallback?.songCount ?: 0).coerceAtLeast(0)

        return Playlist(
            id = id,
            serverId = serverId,
            name = name,
            comment = comment,
            owner = owner,
            isPublic = true,
            songCount = songCount,
            coverArtId = artwork,
            isSmart = isTopList,
            isReadOnly = true,
            sourcePayloadJson = encodePayloadSafely(raw),
        )
    }

    internal fun restoreSongPayload(song: Song): JsonObject {
        val base = parsePayloadObject(song.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(song.id))
        merged.putIfAbsent("title", JsonPrimitive(song.title))
        merged.putIfAbsent("artist", JsonPrimitive(song.displayArtist))
        song.albumTitle?.let { merged.putIfAbsent("album", JsonPrimitive(it)) }
        song.albumId?.let { merged.putIfAbsent("albumId", JsonPrimitive(it)) }
        song.artistId?.let { merged.putIfAbsent("artistId", JsonPrimitive(it)) }
        song.coverArtId?.let { merged.putIfAbsent("artwork", JsonPrimitive(it)) }
        if (song.durationMs > 0L) {
            merged.putIfAbsent("duration", JsonPrimitive(song.durationMs / 1_000.0))
        }
        return JsonObject(merged)
    }

    internal fun restoreAlbumPayload(album: Album): JsonObject {
        val base = parsePayloadObject(album.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(album.id))
        merged.putIfAbsent("title", JsonPrimitive(album.title))
        merged.putIfAbsent("artist", JsonPrimitive(album.displayArtist))
        album.coverArtId?.let { merged.putIfAbsent("artwork", JsonPrimitive(it)) }
        return JsonObject(merged)
    }

    internal fun restoreArtistPayload(artist: Artist): JsonObject {
        val base = parsePayloadObject(artist.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(artist.id))
        merged.putIfAbsent("name", JsonPrimitive(artist.name))
        artist.coverArtId?.let { merged.putIfAbsent("avatar", JsonPrimitive(it)) }
        return JsonObject(merged)
    }

    internal fun restorePlaylistPayload(playlist: Playlist): JsonObject {
        val base = parsePayloadObject(playlist.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(playlist.id))
        merged.putIfAbsent("title", JsonPrimitive(playlist.name))
        playlist.coverArtId?.let {
            merged.putIfAbsent("coverImg", JsonPrimitive(it))
            merged.putIfAbsent("artwork", JsonPrimitive(it))
        }
        playlist.comment?.let { merged.putIfAbsent("description", JsonPrimitive(it)) }
        return JsonObject(merged)
    }

    private fun parsePayloadObject(payloadJson: String?): Map<String, JsonElement> {
        if (payloadJson.isNullOrBlank()) return emptyMap()
        return runCatching { json.parseToJsonElement(payloadJson).jsonObject }.getOrDefault(emptyMap())
    }

    private fun encodePayloadSafely(raw: JsonObject): String {
        val direct = json.encodeToString(JsonObject.serializer(), raw)
        if (direct.length <= MAX_SOURCE_PAYLOAD_CHARS) return direct
        // Strip bulky nested track lists while preserving every scalar and small nested object.
        val trimmed = JsonObject(
            raw.filterValues { value ->
                value !is JsonArray || value.size <= 16
            },
        )
        return json.encodeToString(JsonObject.serializer(), trimmed).take(MAX_SOURCE_PAYLOAD_CHARS)
    }

    private fun parseRecommendTag(obj: JsonObject?): PluginRecommendTag? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = obj.str("title")?.takeIf { it.isNotBlank() } ?: id
        return PluginRecommendTag(id = id, title = title)
    }

    private fun extractDeclaredDomains(sourceCode: String, inspectRoot: JsonObject): List<String> {
        val domains = LinkedHashSet<String>()
        (inspectRoot["webAuth"] as? JsonObject)?.let { web ->
            web.strList("cookieDomains").forEach { raw ->
                val normalized = extractHost(raw)
                    ?: raw.trim().substringAfter("://").substringBefore('/').substringBefore(':').trimStart('.').lowercase(Locale.ROOT)
                if (normalized.isNotEmpty()) domains.add(normalized)
            }
            web.str("loginUrl")?.let { extractHost(it)?.let(domains::add) }
        }
        URL_REGEX.findAll(sourceCode).forEach { match ->
            extractHost(match.value)?.let { host ->
                if (domains.size < MAX_DECLARED_DOMAINS) domains.add(host)
            }
        }
        return domains.toList()
    }

    private fun extractHost(url: String): String? = runCatching {
        URI(url.trim()).host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() && it.contains('.') }
    }.getOrNull()

    companion object {
        private const val DEFAULT_STREAM_TTL_MS: Long = 10 * 60 * 1000L
        private const val MAX_SOURCE_PAYLOAD_CHARS: Int = 65_536
        private const val MAX_DECLARED_DOMAINS: Int = 24
        private const val HERO_CARD_LIMIT: Int = 6
        private const val SHELF_ITEM_LIMIT: Int = 20
        private val URL_REGEX = Regex("""https?://[A-Za-z0-9._-]+(?::\d+)?(?:/[^\s"'`<>)]*)?""")

        internal fun buildDeterministicPluginId(prefix: String, rawName: String): String {
            val normalized = rawName.trim().lowercase(Locale.ROOT)
            val asciiSlug = normalized
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .take(24)
            return if (asciiSlug.length >= 3) {
                "${prefix}_$asciiSlug"
            } else {
                "${prefix}_${sha256Hex(normalized).take(12)}"
            }
        }

        internal fun sha256Hex(text: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }
        }

        internal fun normalizeHttpUrl(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return when {
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
                trimmed.startsWith("http://", ignoreCase = true) -> trimmed
                trimmed.startsWith("//") -> "https:$trimmed"
                else -> null
            }
        }

        internal fun parseStringMap(obj: JsonObject?): Map<String, String> {
            if (obj == null) return emptyMap()
            val out = LinkedHashMap<String, String>()
            for ((k, v) in obj) {
                val prim = v as? JsonPrimitive ?: continue
                prim.contentOrNull?.let { out[k] = it }
            }
            return out
        }
    }
}

internal fun JsonObject.str(key: String): String? {
    val elem = this[key] ?: return null
    if (elem is JsonNull) return null
    val prim = elem as? JsonPrimitive ?: return null
    return prim.contentOrNull?.takeIf { it != "null" && it != "undefined" }
}

internal fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull ?: (this[key] as? JsonPrimitive)?.doubleOrNull?.toInt()

internal fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.longOrNull ?: (this[key] as? JsonPrimitive)?.doubleOrNull?.toLong()

internal fun JsonObject.double(key: String): Double? =
    (this[key] as? JsonPrimitive)?.doubleOrNull

internal fun JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.strList(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }.orEmpty()
