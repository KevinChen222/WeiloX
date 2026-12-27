package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncPageResult
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.PluginPlaybackContinuationContext
import com.amplayer.navidrome.core.source.PluginPlaybackContinuationResult
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import java.util.Locale
import com.amplayer.navidrome.core.source.PluginShareCreateOptions
import com.amplayer.navidrome.core.source.PluginShareLinkResult
import com.amplayer.navidrome.core.source.PluginShareRecord
import com.amplayer.navidrome.core.source.PluginShareTargetType
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * Handles catalog taxonomy (`getMusicFolders`, `getGenres`), full-catalog pagination
 * (`syncCatalogPage`), radio discovery (`getSimilarSongs`, `getRandomSongs`), and share management
 * (`listShares`, `deleteShare`, extended `getShareLink` options).
 */
internal class PluginCatalogSyncDelegate(
    private val invoker: PluginMethodInvoker,
    private val mapper: PluginEntityMapper,
    private val payloadCodec: PluginPayloadCodec,
) {
    suspend fun getMusicFolders(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<MusicFolder> {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_MUSIC_FOLDERS,
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val arr = extractArray(raw, "musicFolders", "folders", "data", "items")
        return arr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val name = (obj.str("name") ?: obj.str("title"))?.trim()?.takeIf { it.isNotEmpty() } ?: id
            MusicFolder(id = id, serverId = serverId, name = name)
        }.toImmutableList()
    }

    suspend fun getGenres(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<Genre> {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_GENRES,
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val arr = extractArray(raw, "genres", "genre", "data", "items")
        return arr.mapNotNull { elem ->
            when (elem) {
                is JsonPrimitive -> {
                    val name = elem.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    Genre(name = name, serverId = serverId)
                }
                is JsonObject -> {
                    val name = (elem.str("name") ?: elem.str("value") ?: elem.str("title"))
                        ?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    Genre(
                        name = name,
                        serverId = serverId,
                        songCount = (elem.int("songCount") ?: 0).coerceAtLeast(0),
                        albumCount = (elem.int("albumCount") ?: 0).coerceAtLeast(0),
                    )
                }
                else -> null
            }
        }.toImmutableList()
    }

    suspend fun syncCatalogPage(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        request: CatalogSyncPageRequest,
        codeBundle: PluginCodeBundle? = null,
        allowOpaqueCoverArtId: Boolean = mapper.isOpaqueCoverArtEnabled(serverId),
    ): CatalogSyncPageResult {
        val reqObj = buildJsonObject {
            put("scope", JsonPrimitive(request.scope.wireKey))
            request.cursor?.takeIf { it.isNotBlank() }?.let { put("cursor", JsonPrimitive(it)) }
            put("limit", JsonPrimitive(request.clampedLimit))
            request.musicFolderId?.takeIf { it.isNotBlank() }?.let { put("musicFolderId", JsonPrimitive(it)) }
            request.albumListType?.let { put("albumListType", JsonPrimitive(it.apiValue)) }
            request.genre?.takeIf { it.isNotBlank() }?.let { put("genre", JsonPrimitive(it)) }
            request.fromYear?.let { put("fromYear", JsonPrimitive(it)) }
            request.toYear?.let { put("toYear", JsonPrimitive(it)) }
            put("background", JsonPrimitive(request.background))
        }
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.SYNC_CATALOG_PAGE,
            args = buildJsonArray { add(reqObj) },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject ?: return CatalogSyncPageResult(scope = request.scope, isEnd = true)
        val scope = CatalogSyncScope.fromWireKey(obj.str("scope")) ?: request.scope

        val songsArr = (obj["songs"] as? JsonArray)
            ?: if (scope == CatalogSyncScope.SONGS) (obj["data"] as? JsonArray) ?: (obj["items"] as? JsonArray) else null
        val albumsArr = (obj["albums"] as? JsonArray)
            ?: if (scope == CatalogSyncScope.ALBUMS || scope == CatalogSyncScope.ALBUM_LIST) {
                (obj["data"] as? JsonArray) ?: (obj["items"] as? JsonArray)
            } else {
                null
            }
        val artistsArr = (obj["artists"] as? JsonArray)
            ?: if (scope == CatalogSyncScope.ARTISTS) (obj["data"] as? JsonArray) ?: (obj["items"] as? JsonArray) else null
        val playlistsArr = (obj["playlists"] as? JsonArray)
            ?: if (scope == CatalogSyncScope.PLAYLISTS) (obj["data"] as? JsonArray) ?: (obj["items"] as? JsonArray) else null

        val songs = songsArr?.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let { mapper.mapSong(serverId, it, defaultTrackNumber = idx + 1, allowOpaqueCoverArtId = allowOpaqueCoverArtId) }
        }?.toImmutableList() ?: persistentListOf()
        val albums = albumsArr?.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapper.mapAlbum(serverId, it, allowOpaqueCoverArtId = allowOpaqueCoverArtId) }
        }?.toImmutableList() ?: persistentListOf()
        val artists = artistsArr?.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapper.mapArtist(serverId, it, allowOpaqueCoverArtId = allowOpaqueCoverArtId) }
        }?.toImmutableList() ?: persistentListOf()
        val playlists = playlistsArr?.mapNotNull { elem ->
            (elem as? JsonObject)?.let {
                mapper.mapPlaylist(serverId, it, isReadOnly = it.bool("isReadOnly") ?: false, allowOpaqueCoverArtId = allowOpaqueCoverArtId)
            }
        }?.toImmutableList() ?: persistentListOf()

        val starredObj = obj["starred"] as? JsonObject
        val starred = starredObj?.let { s ->
            StarredItems(
                artists = (s["artists"] as? JsonArray).orEmpty().mapNotNull { elem ->
                    (elem as? JsonObject)?.let { mapper.mapArtist(serverId, it, allowOpaqueCoverArtId = allowOpaqueCoverArtId) }
                }.toImmutableList(),
                albums = (s["albums"] as? JsonArray).orEmpty().mapNotNull { elem ->
                    (elem as? JsonObject)?.let { mapper.mapAlbum(serverId, it, allowOpaqueCoverArtId = allowOpaqueCoverArtId) }
                }.toImmutableList(),
                songs = (s["songs"] as? JsonArray).orEmpty().mapNotNull { elem ->
                    (elem as? JsonObject)?.let { mapper.mapSong(serverId, it, allowOpaqueCoverArtId = allowOpaqueCoverArtId) }
                }.toImmutableList(),
            )
        }

        val nextCursor = obj.str("nextCursor")?.trim()?.takeIf { it.isNotEmpty() }
        val isEnd = obj.bool("isEnd") ?: (nextCursor == null)
        return CatalogSyncPageResult(
            scope = scope,
            songs = songs,
            albums = albums,
            artists = artists,
            playlists = playlists,
            starred = starred,
            nextCursor = if (isEnd) null else nextCursor,
            isEnd = isEnd,
            totalCount = obj.int("totalCount")?.takeIf { it >= 0 },
            serverModifiedEpochMs = PluginEntityRichMetadataMapper.parseTimestampMs(
                obj,
                "serverModifiedEpochMs",
                "serverModifiedAt",
                "lastModified",
            ),
        )
    }

    suspend fun getSimilarSongs(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        song: Song,
        count: Int = 20,
        codeBundle: PluginCodeBundle? = null,
        allowOpaqueCoverArtId: Boolean = mapper.isOpaqueCoverArtEnabled(serverId),
    ): ImmutableList<Song> {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_SIMILAR_SONGS,
            args = buildJsonArray {
                add(payloadCodec.restoreSongPayload(song))
                add(JsonPrimitive(count.coerceIn(1, 200)))
            },
            codeBundle = codeBundle,
        )
        val arr = extractArray(raw, "songs", "data", "items", "list")
        return arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapper.mapSong(serverId, it, allowOpaqueCoverArtId = allowOpaqueCoverArtId) }
        }.toImmutableList()
    }

    suspend fun getRandomSongs(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        request: PluginRandomSongsRequest = PluginRandomSongsRequest(),
        codeBundle: PluginCodeBundle? = null,
        allowOpaqueCoverArtId: Boolean = mapper.isOpaqueCoverArtEnabled(serverId),
    ): ImmutableList<Song> {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_RANDOM_SONGS,
            args = buildJsonArray {
                add(
                    buildJsonObject {
                        put("size", JsonPrimitive(request.clampedSize))
                        request.genre?.takeIf { it.isNotBlank() }?.let { put("genre", JsonPrimitive(it)) }
                        request.musicFolderId?.takeIf { it.isNotBlank() }?.let { put("musicFolderId", JsonPrimitive(it)) }
                    },
                )
            },
            codeBundle = codeBundle,
        )
        val arr = extractArray(raw, "songs", "data", "items", "list")
        return arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapper.mapSong(serverId, it, allowOpaqueCoverArtId = allowOpaqueCoverArtId) }
        }.toImmutableList()
    }

    suspend fun listShares(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
        allowOpaqueCoverArtId: Boolean = mapper.isOpaqueCoverArtEnabled(serverId),
    ): ImmutableList<PluginShareRecord> {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.LIST_SHARES,
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val arr = extractArray(raw, "shares", "data", "items")
        return arr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val validUrl = PluginShareUrlExtractor.normalizeValidHttpShareUrl(obj.str("url") ?: obj.str("shareUrl"))
                ?: return@mapNotNull null
            val entries = ((obj["entries"] as? JsonArray) ?: (obj["entry"] as? JsonArray) ?: JsonArray(emptyList()))
                .mapNotNull { e ->
                    (e as? JsonObject)?.let { mapper.mapSong(serverId, it, allowOpaqueCoverArtId = allowOpaqueCoverArtId) }
                }.toImmutableList()
            PluginShareRecord(
                id = id,
                url = validUrl,
                description = obj.str("description")?.trim()?.takeIf { it.isNotEmpty() },
                username = obj.str("username")?.trim()?.takeIf { it.isNotEmpty() },
                createdAtEpochMs = PluginEntityRichMetadataMapper.parseTimestampMs(obj, "createdAtEpochMs", "createdAt", "created"),
                expiresAtEpochMs = PluginEntityRichMetadataMapper.parseTimestampMs(obj, "expiresAtEpochMs", "expiresAt", "expires"),
                lastVisitedAtEpochMs = PluginEntityRichMetadataMapper.parseTimestampMs(obj, "lastVisitedAtEpochMs", "lastVisitedAt", "lastVisited"),
                visitCount = (obj.int("visitCount") ?: 0).coerceAtLeast(0),
                entries = entries,
            )
        }.toImmutableList()
    }

    suspend fun deleteShare(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        shareId: String,
        codeBundle: PluginCodeBundle? = null,
    ): Boolean {
        val trimmed = shareId.trim()
        require(trimmed.isNotEmpty()) { "shareId must not be blank" }
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.DELETE_SHARE,
            args = buildJsonArray { add(JsonPrimitive(trimmed)) },
            codeBundle = codeBundle,
        )
        return invoker.parseMutationBooleanResult(raw, defaultValue = true, methodName = "deleteShare", valueKey = "deleted")
    }

    suspend fun getShareLinkWithOptions(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        targetType: PluginShareTargetType,
        targetId: String,
        targetPayloadJson: String? = null,
        options: PluginShareCreateOptions? = null,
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
                if (options != null) {
                    add(
                        buildJsonObject {
                            if (options.ids.isNotEmpty()) {
                                put("ids", buildJsonArray { options.ids.forEach { add(JsonPrimitive(it)) } })
                            }
                            options.description?.takeIf { it.isNotBlank() }?.let { put("description", JsonPrimitive(it)) }
                            options.expiresEpochMs?.let { put("expiresEpochMs", JsonPrimitive(it)) }
                        },
                    )
                }
            },
            codeBundle = codeBundle,
        )
        return when (raw) {
            is JsonPrimitive -> raw.takeIf { it.isString }?.contentOrNull
                ?.let(PluginShareUrlExtractor::normalizeValidHttpShareUrl)
                ?.let { PluginShareLinkResult(url = it) }
            is JsonObject -> {
                val rawUrl = raw.str("url") ?: raw.str("shareUrl") ?: raw.str("webUrl")
                    ?: raw.str("externalUrl") ?: raw.str("shareLink") ?: raw.str("link")
                val validUrl = PluginShareUrlExtractor.normalizeValidHttpShareUrl(rawUrl) ?: return null
                PluginShareLinkResult(
                    url = validUrl,
                    title = raw.str("title")?.trim()?.takeIf { it.isNotEmpty() },
                    text = raw.str("text")?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
            else -> null
        }
    }

    suspend fun getPlaybackContinuation(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        song: Song,
        context: PluginPlaybackContinuationContext = PluginPlaybackContinuationContext(),
        codeBundle: PluginCodeBundle? = null,
        allowOpaqueCoverArtId: Boolean = mapper.isOpaqueCoverArtEnabled(serverId),
    ): PluginPlaybackContinuationResult {
        val clampedMax = context.clampedMaxItems
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_PLAYBACK_CONTINUATION,
            args = buildJsonArray {
                add(payloadCodec.restoreSongPayload(song))
                add(
                    buildJsonObject {
                        put("entryPoint", JsonPrimitive(context.entryPoint.trim().ifEmpty { "search" }))
                        put("maxItems", JsonPrimitive(clampedMax))
                    },
                )
            },
            codeBundle = codeBundle,
        )
        val arr = extractArray(raw, "songs", "data", "items", "list")
        val seenKeys = HashSet<Pair<ServerId, String>>(arr.size + 1).apply { add(song.serverId to song.id) }
        val songs = buildList(minOf(arr.size, clampedMax)) {
            for (elem in arr) {
                if (size >= clampedMax) break
                val obj = elem as? JsonObject ?: continue
                val mapped = mapper.mapSong(serverId, obj, allowOpaqueCoverArtId = allowOpaqueCoverArtId) ?: continue
                if (seenKeys.add(mapped.serverId to mapped.id)) add(mapped)
            }
        }.toImmutableList()
        val sourceContext = (raw as? JsonObject)?.get("sourceContext")?.let { it as? JsonObject }?.let { ctxObj ->
            val title = ctxObj.str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: return@let null
            val type = parseQueueSourceType(ctxObj.str("type"))
            val sourceId = ctxObj.str("sourceId")?.trim()?.takeIf { it.isNotEmpty() }
            QueueSourceContext(title = title, type = type, sourceId = sourceId)
        }
        return PluginPlaybackContinuationResult(songs = songs, sourceContext = sourceContext)
    }

    private fun parseQueueSourceType(raw: String?): QueueSourceType = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "album" -> QueueSourceType.ALBUM
        "playlist", "sheet" -> QueueSourceType.PLAYLIST
        "artist" -> QueueSourceType.ARTIST
        "genre" -> QueueSourceType.GENRE
        "liked_songs" -> QueueSourceType.LIKED_SONGS
        "library_songs" -> QueueSourceType.LIBRARY_SONGS
        "search" -> QueueSourceType.SEARCH
        "radio" -> QueueSourceType.RADIO
        "offline_downloads" -> QueueSourceType.OFFLINE_DOWNLOADS
        "daily_recommendations" -> QueueSourceType.DAILY_RECOMMENDATIONS
        "podcast" -> QueueSourceType.PODCAST
        else -> QueueSourceType.PLAYLIST
    }

    private fun extractArray(raw: JsonElement, vararg keys: String): JsonArray = when (raw) {
        is JsonArray -> raw
        is JsonObject -> keys.firstNotNullOfOrNull { raw[it] as? JsonArray } ?: JsonArray(emptyList())
        else -> JsonArray(emptyList())
    }
}
