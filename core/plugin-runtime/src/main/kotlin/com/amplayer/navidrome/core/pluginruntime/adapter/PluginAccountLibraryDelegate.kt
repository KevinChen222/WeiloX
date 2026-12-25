package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginScriptException
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginRemotePlayQueue
import com.amplayer.navidrome.core.source.PluginSavePlayQueueRequest
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.SourceCapabilities
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * Handles user account library queries, personalized daily recommendations, personal FM,
 * like/save mutations, and user playlist CRUD + track reordering.
 */
internal class PluginAccountLibraryDelegate(
    private val invoker: PluginMethodInvoker,
    private val mapper: PluginEntityMapper,
    private val payloadCodec: PluginPayloadCodec,
    private val clockMs: () -> Long,
) {
    suspend fun getUserPlaylists(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        capabilities: SourceCapabilities,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginUserPlaylistsPage {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_USER_PLAYLISTS,
            args = buildJsonArray { add(JsonPrimitive(safePage)) },
            codeBundle = codeBundle,
        )
        val createdEditable = capabilities.supportsPlaylistEditTracks

        if (raw is JsonArray) {
            return splitFlatUserPlaylists(
                serverId = serverId,
                items = raw,
                page = safePage,
                isEnd = true,
                createdEditable = createdEditable,
            )
        }
        val obj = raw as? JsonObject ?: return PluginUserPlaylistsPage(page = safePage, isEnd = true)
        val isEnd = obj.bool("isEnd") ?: true

        val hasGroupedFields = obj.containsKey("likedPlaylist") ||
            obj.containsKey("liked") ||
            obj.containsKey("created") ||
            obj.containsKey("subscribed")

        if (hasGroupedFields) {
            val likedObj = (obj["likedPlaylist"] as? JsonObject) ?: (obj["liked"] as? JsonObject)
            val likedPlaylist = likedObj?.let { mapper.mapPlaylist(serverId, it, isReadOnly = true) }
            val createdList = (obj["created"] as? JsonArray)
                ?.mapNotNull { elem ->
                    (elem as? JsonObject)?.let { item ->
                        mapper.mapPlaylist(serverId, item, isReadOnly = !createdEditable)
                    }
                }
                ?.filter { it.id != likedPlaylist?.id }
                .orEmpty()
            val seenIds = HashSet<String>().apply {
                likedPlaylist?.id?.let(::add)
                createdList.forEach { add(it.id) }
            }
            val subscribedList = (obj["subscribed"] as? JsonArray)
                ?.mapNotNull { elem ->
                    (elem as? JsonObject)?.let { item ->
                        mapper.mapPlaylist(serverId, item, isReadOnly = true)
                    }
                }
                ?.filter { it.id !in seenIds }
                .orEmpty()
            val isEmptyPage = likedPlaylist == null && createdList.isEmpty() && subscribedList.isEmpty()
            return PluginUserPlaylistsPage(
                likedPlaylist = likedPlaylist,
                created = createdList.toImmutableList(),
                subscribed = subscribedList.toImmutableList(),
                page = safePage,
                isEnd = isEnd || isEmptyPage,
            )
        }

        val dataArr = (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        return splitFlatUserPlaylists(
            serverId = serverId,
            items = dataArr,
            page = safePage,
            isEnd = isEnd,
            createdEditable = createdEditable,
        )
    }

    suspend fun getUserLikedSongs(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Song> {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_USER_LIKED_SONGS,
            args = buildJsonArray { add(JsonPrimitive(safePage)) },
            codeBundle = codeBundle,
        )
        val (arr, declaredIsEnd) = invoker.extractArrayAndIsEnd(raw)
        val songs = arr.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let { item ->
                mapper.mapSong(
                    serverId = serverId,
                    raw = item,
                    defaultTrackNumber = if (safePage == 1) idx + 1 else null,
                )?.copy(isStarred = true)
            }
        }
        return PluginCatalogPage(
            items = songs.toImmutableList(),
            page = safePage,
            isEnd = declaredIsEnd || songs.isEmpty(),
        )
    }

    suspend fun getUserLikedSongIds(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableSet<String> {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_USER_LIKED_SONG_IDS,
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["ids"] as? JsonArray) ?: (raw["data"] as? JsonArray)
            else -> null
        } ?: return persistentSetOf()
        val ids = LinkedHashSet<String>()
        for (elem in arr) {
            val id = (elem as? JsonPrimitive)?.contentOrNull?.trim()
            if (!id.isNullOrEmpty() && id != "null" && id != "undefined") {
                ids.add(id)
            }
        }
        return ids.toImmutableSet()
    }

    suspend fun getUserSavedAlbums(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Album> {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_USER_SAVED_ALBUMS,
            args = buildJsonArray { add(JsonPrimitive(safePage)) },
            codeBundle = codeBundle,
        )
        val (arr, declaredIsEnd) = invoker.extractArrayAndIsEnd(raw)
        val albums = arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapper.mapAlbum(serverId, it)?.copy(isStarred = true) }
        }
        return PluginCatalogPage(
            items = albums.toImmutableList(),
            page = safePage,
            isEnd = declaredIsEnd || albums.isEmpty(),
        )
    }

    suspend fun getUserFollowedArtists(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Artist> {
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_USER_FOLLOWED_ARTISTS,
            args = buildJsonArray { add(JsonPrimitive(safePage)) },
            codeBundle = codeBundle,
        )
        val (arr, declaredIsEnd) = invoker.extractArrayAndIsEnd(raw)
        val artists = arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapper.mapArtist(serverId, it)?.copy(isStarred = true) }
        }
        return PluginCatalogPage(
            items = artists.toImmutableList(),
            page = safePage,
            isEnd = declaredIsEnd || artists.isEmpty(),
        )
    }

    suspend fun getUserRecentSongs(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        limit: Int,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<Song> {
        val safeLimit = limit.coerceIn(1, 500)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_USER_RECENT_SONGS,
            args = buildJsonArray { add(JsonPrimitive(safeLimit)) },
            codeBundle = codeBundle,
        )
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["data"] as? JsonArray)
                ?: (raw["list"] as? JsonArray)
                ?: (raw["songs"] as? JsonArray)
            else -> null
        } ?: return persistentListOf()
        return arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapper.mapSong(serverId, it) }
        }.take(safeLimit).toImmutableList()
    }

    suspend fun getDailyRecommendSongs(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): PluginDailyRecommendSongs {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_DAILY_RECOMMEND_SONGS,
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["data"] as? JsonArray)
                ?: (raw["songs"] as? JsonArray)
                ?: (raw["musicList"] as? JsonArray)
            else -> null
        } ?: return PluginDailyRecommendSongs()

        val reasons = LinkedHashMap<String, String>()
        (obj?.get("reasonBySongId") as? JsonObject)?.let { mapObj ->
            for ((k, v) in mapObj) {
                val text = (v as? JsonPrimitive)?.contentOrNull?.trim()
                if (k.isNotBlank() && !text.isNullOrEmpty()) {
                    reasons[k] = text
                }
            }
        }
        val songs = ArrayList<Song>(arr.size)
        arr.forEachIndexed { idx, elem ->
            val itemObj = elem as? JsonObject ?: return@forEachIndexed
            val song = mapper.mapSong(serverId, itemObj, defaultTrackNumber = idx + 1) ?: return@forEachIndexed
            songs.add(song)
            val reason = (itemObj.str("recommendReason") ?: itemObj.str("reason"))?.trim()
            if (!reason.isNullOrEmpty() && song.id !in reasons) {
                reasons[song.id] = reason
            }
        }
        return PluginDailyRecommendSongs(
            songs = songs.toImmutableList(),
            title = obj?.str("title")?.takeIf { it.isNotBlank() },
            subtitle = obj?.str("subtitle")?.takeIf { it.isNotBlank() },
            dateLabel = obj?.str("dateLabel")?.takeIf { it.isNotBlank() },
            reasonBySongId = if (reasons.isEmpty()) persistentMapOf() else reasons.toImmutableMap(),
        )
    }

    suspend fun getDailyRecommendPlaylists(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<Playlist> {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_DAILY_RECOMMEND_PLAYLISTS,
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["data"] as? JsonArray) ?: (raw["playlists"] as? JsonArray)
            else -> null
        } ?: return persistentListOf()
        return arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapper.mapPlaylist(serverId, it) }
        }.toImmutableList()
    }

    suspend fun getPersonalFm(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<Song> {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_PERSONAL_FM,
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["data"] as? JsonArray) ?: (raw["songs"] as? JsonArray)
            else -> null
        } ?: return persistentListOf()
        return arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapper.mapSong(serverId, it) }
        }.toImmutableList()
    }

    suspend fun setSongLiked(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        song: Song,
        liked: Boolean,
        codeBundle: PluginCodeBundle? = null,
    ): Boolean {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.SET_SONG_LIKED,
            args = buildJsonArray {
                add(payloadCodec.restoreSongPayload(song))
                add(JsonPrimitive(liked))
            },
            codeBundle = codeBundle,
        )
        return invoker.parseMutationBooleanResult(raw, defaultValue = liked, methodName = "setSongLiked", valueKey = "liked")
    }

    suspend fun setSongRating(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        song: Song,
        rating: Int,
        codeBundle: PluginCodeBundle? = null,
    ): Boolean {
        require(rating in 0..5) { "rating must be in 0..5, got $rating" }
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.SET_SONG_RATING,
            args = buildJsonArray {
                add(payloadCodec.restoreSongPayload(song))
                add(JsonPrimitive(rating))
            },
            codeBundle = codeBundle,
        )
        return when (raw) {
            is JsonPrimitive -> raw.booleanOrNull ?: true
            is JsonObject -> {
                if (raw.bool("ok") == false) {
                    throw PluginScriptException(raw.str("message") ?: "setSongRating failed")
                }
                raw.bool("ok") ?: true
            }
            else -> true
        }
    }

    suspend fun checkCollectionSaved(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        type: PluginCollectionType,
        targetId: String,
        targetPayloadJson: String? = null,
        codeBundle: PluginCodeBundle? = null,
    ): Boolean {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.CHECK_COLLECTION_SAVED,
            args = buildJsonArray {
                add(JsonPrimitive(type.wireKey))
                add(payloadCodec.restoreCollectionTargetPayload(targetId = targetId, targetPayloadJson = targetPayloadJson))
            },
            codeBundle = codeBundle,
        )
        return when (raw) {
            is JsonPrimitive -> raw.booleanOrNull ?: false
            is JsonObject -> raw.bool("saved")
                ?: raw.bool("isSub")
                ?: raw.bool("followed")
                ?: raw.bool("subscribed")
                ?: raw.bool("subed")
                ?: false
            else -> false
        }
    }

    suspend fun setCollectionSaved(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        type: PluginCollectionType,
        targetId: String,
        saved: Boolean,
        targetPayloadJson: String? = null,
        codeBundle: PluginCodeBundle? = null,
    ): Boolean {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.SET_COLLECTION_SAVED,
            args = buildJsonArray {
                add(JsonPrimitive(type.wireKey))
                add(payloadCodec.restoreCollectionTargetPayload(targetId = targetId, targetPayloadJson = targetPayloadJson))
                add(JsonPrimitive(saved))
            },
            codeBundle = codeBundle,
        )
        return invoker.parseMutationBooleanResult(
            raw = raw,
            defaultValue = saved,
            methodName = "setCollectionSaved",
            valueKey = "saved",
        )
    }

    suspend fun createPlaylist(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        request: PluginPlaylistCreateRequest,
        capabilities: SourceCapabilities,
        codeBundle: PluginCodeBundle? = null,
    ): Playlist {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.CREATE_PLAYLIST,
            args = buildJsonArray {
                add(
                    buildJsonObject {
                        put("title", JsonPrimitive(request.title))
                        request.description?.let { put("description", JsonPrimitive(it)) }
                        put("isPrivate", JsonPrimitive(request.isPrivate))
                        if (request.initialSongs.isNotEmpty()) {
                            put("initialSongs", buildJsonArray { request.initialSongs.forEach { add(payloadCodec.restoreSongPayload(it)) } })
                        }
                    },
                )
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: throw PluginScriptException("createPlaylist returned empty result")
        if (obj.bool("ok") == false) {
            throw PluginScriptException(obj.str("message") ?: "createPlaylist failed")
        }
        val sheetObj = (obj["playlist"] as? JsonObject) ?: (obj["sheetItem"] as? JsonObject) ?: obj
        val fallback = Playlist(
            id = sheetObj.str("id")?.takeIf { it.isNotBlank() } ?: "pl_${clockMs()}", serverId = serverId,
            name = request.title, comment = request.description, isPublic = !request.isPrivate,
            songCount = request.initialSongs.size, isReadOnly = !capabilities.supportsPlaylistEditTracks,
        )
        return mapper.mapPlaylist(serverId, sheetObj, isReadOnly = !capabilities.supportsPlaylistEditTracks, fallback = fallback) ?: fallback
    }

    suspend fun deletePlaylist(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        codeBundle: PluginCodeBundle? = null,
    ) {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.DELETE_PLAYLIST,
            args = buildJsonArray { add(payloadCodec.restorePlaylistPayload(playlist)) },
            codeBundle = codeBundle,
        )
        invoker.assertMutationSucceeded(raw, methodName = "deletePlaylist")
    }

    suspend fun addSongsToPlaylist(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        songs: List<Song>,
        codeBundle: PluginCodeBundle? = null,
    ) {
        if (songs.isEmpty()) return
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.ADD_SONGS_TO_PLAYLIST,
            args = buildJsonArray {
                add(payloadCodec.restorePlaylistPayload(playlist))
                add(buildJsonArray { songs.forEach { add(payloadCodec.restoreSongPayload(it)) } })
            },
            codeBundle = codeBundle,
        )
        invoker.assertMutationSucceeded(raw, methodName = "addSongsToPlaylist")
    }

    suspend fun removeSongsFromPlaylist(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        songs: List<Song>,
        codeBundle: PluginCodeBundle? = null,
    ) {
        if (songs.isEmpty()) return
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.REMOVE_SONGS_FROM_PLAYLIST,
            args = buildJsonArray {
                add(payloadCodec.restorePlaylistPayload(playlist))
                add(buildJsonArray { songs.forEach { add(payloadCodec.restoreSongPayload(it)) } })
            },
            codeBundle = codeBundle,
        )
        invoker.assertMutationSucceeded(raw, methodName = "removeSongsFromPlaylist")
    }

    suspend fun renamePlaylist(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        newTitle: String,
        codeBundle: PluginCodeBundle? = null,
    ): Playlist {
        val trimmedTitle = newTitle.trim()
        require(trimmedTitle.isNotEmpty()) { "New playlist title must not be blank" }
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.RENAME_PLAYLIST,
            args = buildJsonArray {
                add(payloadCodec.restorePlaylistPayload(playlist))
                add(JsonPrimitive(trimmedTitle))
            },
            codeBundle = codeBundle,
        )
        invoker.assertMutationSucceeded(raw, methodName = "renamePlaylist")
        val updatedFallback = playlist.copy(name = trimmedTitle)
        val obj = raw as? JsonObject ?: return updatedFallback
        val sheetObj = (obj["playlist"] as? JsonObject) ?: (obj["sheetItem"] as? JsonObject) ?: obj
        return if (sheetObj.str("id") != null || sheetObj.str("title") != null || sheetObj.str("name") != null) {
            mapper.mapPlaylist(
                serverId = serverId,
                raw = sheetObj,
                isTopList = playlist.isSmart,
                isReadOnly = playlist.isReadOnly,
                fallback = updatedFallback,
            )?.copy(name = sheetObj.str("title") ?: sheetObj.str("name") ?: trimmedTitle)
                ?: updatedFallback
        } else {
            updatedFallback
        }
    }

    suspend fun reorderPlaylistTracks(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        fromIndex: Int,
        toIndex: Int,
        codeBundle: PluginCodeBundle? = null,
    ) {
        require(fromIndex >= 0 && toIndex >= 0) { "Track reorder indices must be >= 0" }
        if (fromIndex == toIndex) return
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.REORDER_PLAYLIST_TRACKS,
            args = buildJsonArray {
                add(payloadCodec.restorePlaylistPayload(playlist))
                add(JsonPrimitive(fromIndex))
                add(JsonPrimitive(toIndex))
            },
            codeBundle = codeBundle,
        )
        invoker.assertMutationSucceeded(raw, methodName = "reorderPlaylistTracks")
    }

    suspend fun getPlayQueue(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): PluginRemotePlayQueue? {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_PLAY_QUEUE,
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject ?: return null
        val arr = (obj["entries"] as? JsonArray)
            ?: (obj["entry"] as? JsonArray)
            ?: (obj["songs"] as? JsonArray)
            ?: (obj["items"] as? JsonArray)
            ?: (obj["data"] as? JsonArray)
            ?: JsonArray(emptyList())
        val entries = arr.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let { item ->
                mapper.mapSong(serverId = serverId, raw = item, defaultTrackNumber = idx + 1)
            }
        }.toImmutableList()
        val declaredIndex = obj.int("currentIndex")
        val declaredSongId = (obj.str("currentSongId") ?: obj.str("current"))?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedIndex = declaredIndex?.takeIf { it in entries.indices }
            ?: declaredSongId?.let { targetId -> entries.indexOfFirst { it.id == targetId }.takeIf { it >= 0 } }
        val resolvedSongId = declaredSongId ?: resolvedIndex?.let { entries[it].id }
        val positionMs = (obj.long("positionMs") ?: obj.long("position") ?: 0L).coerceAtLeast(0L)
        val changedEpochMs = obj.long("changedEpochMs")?.takeIf { it > 0L }
            ?: obj.long("changedAt")?.takeIf { it > 0L }
            ?: obj.long("updatedAt")?.takeIf { it > 0L }
            ?: parseIsoTimestampMs(obj.str("changed") ?: obj.str("changedIso") ?: obj.str("updatedAt"))
        val changedBy = (obj.str("changedBy") ?: obj.str("client") ?: obj.str("device"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        return PluginRemotePlayQueue(
            entries = entries,
            currentIndex = resolvedIndex,
            currentSongId = resolvedSongId,
            positionMs = positionMs,
            changedEpochMs = changedEpochMs,
            changedBy = changedBy,
        )
    }

    suspend fun savePlayQueue(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        request: PluginSavePlayQueueRequest,
        codeBundle: PluginCodeBundle? = null,
    ): Boolean {
        val payload = buildJsonObject {
            put(
                "songs",
                buildJsonArray {
                    request.songs.forEach { add(payloadCodec.restoreSongPayload(it)) }
                },
            )
            put(
                "songIds",
                buildJsonArray {
                    request.songs.forEach { add(JsonPrimitive(it.id)) }
                },
            )
            request.currentIndex?.let { put("currentIndex", JsonPrimitive(it)) }
            request.currentSongId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                put("currentSongId", JsonPrimitive(it))
            }
            put("positionMs", JsonPrimitive(request.positionMs.coerceAtLeast(0L)))
        }
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.SAVE_PLAY_QUEUE,
            args = buildJsonArray { add(payload) },
            codeBundle = codeBundle,
        )
        return when (raw) {
            is JsonPrimitive -> raw.booleanOrNull ?: true
            is JsonObject -> {
                if (raw.bool("ok") == false) {
                    throw PluginScriptException(raw.str("message") ?: "savePlayQueue failed")
                }
                raw.bool("ok") ?: true
            }
            else -> true
        }
    }

    private fun parseIsoTimestampMs(raw: String?): Long? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { Instant.parse(trimmed).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }
            .recoverCatching { LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC).toEpochMilli() }
            .getOrNull()
    }

    private fun splitFlatUserPlaylists(
        serverId: ServerId,
        items: JsonArray,
        page: Int,
        isEnd: Boolean,
        createdEditable: Boolean,
    ): PluginUserPlaylistsPage {
        var liked: Playlist? = null
        val created = ArrayList<Playlist>()
        val subscribed = ArrayList<Playlist>()
        for (elem in items) {
            val item = elem as? JsonObject ?: continue
            val groupHint = item.str("group")?.trim()?.lowercase(Locale.ROOT)
            val isLiked = item.bool("isLiked") == true || groupHint == "liked" || groupHint == "liked_songs"
            val isSubscribed = item.bool("subscribed") == true ||
                item.bool("isSubscribed") == true ||
                item.bool("isCreated") == false ||
                groupHint == "subscribed"
            when {
                isLiked && liked == null -> {
                    liked = mapper.mapPlaylist(serverId, item, isReadOnly = true)
                }
                isSubscribed -> {
                    mapper.mapPlaylist(serverId, item, isReadOnly = true)?.let(subscribed::add)
                }
                else -> {
                    mapper.mapPlaylist(serverId, item, isReadOnly = !createdEditable)?.let(created::add)
                }
            }
        }
        val filteredCreated = created.filter { it.id != liked?.id }.toImmutableList()
        val filteredSubscribed = subscribed.filter { it.id != liked?.id }.toImmutableList()
        val isEmptyPage = liked == null && filteredCreated.isEmpty() && filteredSubscribed.isEmpty()
        return PluginUserPlaylistsPage(
            likedPlaylist = liked,
            created = filteredCreated,
            subscribed = filteredSubscribed,
            page = page,
            isEnd = isEnd || isEmptyPage,
        )
    }
}
