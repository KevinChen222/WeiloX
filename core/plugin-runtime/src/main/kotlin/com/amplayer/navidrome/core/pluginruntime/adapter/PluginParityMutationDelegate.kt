package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPlaylistMetadataPatch
import com.amplayer.navidrome.core.source.PluginPlaylistReplaceRequest
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * Handles extended write mutations (`scrobble`, `updatePlaylistMetadata`, `replacePlaylistTracks`,
 * index-aware `removeSongsFromPlaylist`, and `createPlaylist` with initial tracks).
 */
internal class PluginParityMutationDelegate(
    private val invoker: PluginMethodInvoker,
    private val mapper: PluginEntityMapper,
    private val payloadCodec: PluginPayloadCodec,
) {
    fun buildCreatePlaylistPayload(request: PluginPlaylistCreateRequest): JsonObject = buildJsonObject {
        put("title", JsonPrimitive(request.title))
        request.description?.let { put("description", JsonPrimitive(it)) }
        put("isPrivate", JsonPrimitive(request.isPrivate))
        if (request.initialSongs.isNotEmpty()) {
            put(
                "initialSongs",
                buildJsonArray { request.initialSongs.forEach { add(payloadCodec.restoreSongPayload(it)) } },
            )
        }
    }

    suspend fun scrobble(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        request: PluginScrobbleRequest,
        codeBundle: PluginCodeBundle? = null,
    ): Boolean {
        val payload = buildJsonObject {
            put(
                "items",
                buildJsonArray {
                    for (item in request.items) {
                        add(
                            buildJsonObject {
                                put("song", payloadCodec.restoreSongPayload(item.song))
                                (item.playedAtEpochMs ?: item.startedAtEpochMs)?.let { put("playedAtEpochMs", JsonPrimitive(it)) }
                                item.startedAtEpochMs?.let { put("startedAtEpochMs", JsonPrimitive(it)) }
                                item.endedAtEpochMs?.let { put("endedAtEpochMs", JsonPrimitive(it)) }
                                item.playedDurationMs?.let { put("playedDurationMs", JsonPrimitive(it)) }
                                item.durationMs?.let { put("durationMs", JsonPrimitive(it)) }
                                item.startPositionMs?.let { put("startPositionMs", JsonPrimitive(it)) }
                                item.endPositionMs?.let { put("endPositionMs", JsonPrimitive(it)) }
                                item.playbackSpeed?.takeIf { it.isFinite() && it > 0f }?.let {
                                    put("playbackSpeed", JsonPrimitive(it))
                                }
                                item.endReason?.let { put("endReason", JsonPrimitive(it.wireKey)) }
                                item.eventType?.let { put("eventType", JsonPrimitive(it.wireKey)) }
                                item.mediaType?.let { put("mediaType", JsonPrimitive(it.wireKey)) }
                                item.sourceContext?.let { ctx ->
                                    put(
                                        "sourceContext",
                                        buildJsonObject {
                                            put("type", JsonPrimitive(ctx.type.wireKey))
                                            ctx.sourceId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                                                put("sourceId", JsonPrimitive(it))
                                            }
                                            ctx.title?.trim()?.takeIf { it.isNotEmpty() }?.let {
                                                put("title", JsonPrimitive(it))
                                            }
                                        },
                                    )
                                }
                                item.isOfflinePlayback?.let { put("isOfflinePlayback", JsonPrimitive(it)) }
                            },
                        )
                    }
                },
            )
            put("submission", JsonPrimitive(request.submission))
        }
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.SCROBBLE,
            args = buildJsonArray { add(payload) },
            codeBundle = codeBundle,
        )
        return invoker.parseMutationBooleanResult(raw, defaultValue = true, methodName = "scrobble", valueKey = "ok")
    }

    suspend fun updatePlaylistMetadata(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        patch: PluginPlaylistMetadataPatch,
        codeBundle: PluginCodeBundle? = null,
    ): Playlist {
        if (patch.isEmpty) return playlist
        val patchObj = buildJsonObject {
            patch.title?.trim()?.takeIf { it.isNotEmpty() }?.let { put("title", JsonPrimitive(it)) }
            patch.description?.let { put("description", JsonPrimitive(it)) }
            patch.isPrivate?.let { put("isPrivate", JsonPrimitive(it)) }
        }
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.UPDATE_PLAYLIST_METADATA,
            args = buildJsonArray {
                add(payloadCodec.restorePlaylistPayload(playlist))
                add(patchObj)
            },
            codeBundle = codeBundle,
        )
        invoker.assertMutationSucceeded(raw, methodName = "updatePlaylistMetadata")
        val fallback = playlist.copy(
            name = patch.title?.trim()?.takeIf { it.isNotEmpty() } ?: playlist.name,
            comment = patch.description ?: playlist.comment,
            isPublic = patch.isPrivate?.let { !it } ?: playlist.isPublic,
        )
        val obj = raw as? JsonObject ?: return fallback
        val sheetObj = (obj["playlist"] as? JsonObject) ?: (obj["sheetItem"] as? JsonObject) ?: obj
        return if (sheetObj.str("id") != null || sheetObj.str("title") != null || sheetObj.str("name") != null) {
            mapper.mapPlaylist(
                serverId = serverId,
                raw = sheetObj,
                isTopList = playlist.isSmart,
                isReadOnly = playlist.isReadOnly,
                fallback = fallback,
            ) ?: fallback
        } else {
            fallback
        }
    }

    suspend fun replacePlaylistTracks(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        songs: List<Song>,
        request: PluginPlaylistReplaceRequest = PluginPlaylistReplaceRequest(),
        codeBundle: PluginCodeBundle? = null,
    ): PlaylistWithSongs {
        val optionsObj = buildJsonObject {
            request.name?.trim()?.takeIf { it.isNotEmpty() }?.let { put("name", JsonPrimitive(it)) }
            request.isPrivate?.let { put("isPrivate", JsonPrimitive(it)) }
            put("enforcePrivateLock", JsonPrimitive(request.enforcePrivateLock))
        }
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.REPLACE_PLAYLIST_TRACKS,
            args = buildJsonArray {
                add(payloadCodec.restorePlaylistPayload(playlist))
                add(buildJsonArray { songs.forEach { add(payloadCodec.restoreSongPayload(it)) } })
                add(optionsObj)
            },
            codeBundle = codeBundle,
        )
        invoker.assertMutationSucceeded(raw, methodName = "replacePlaylistTracks")
        val fallbackPlaylist = playlist.copy(
            name = request.name?.trim()?.takeIf { it.isNotEmpty() } ?: playlist.name,
            isPublic = if (request.enforcePrivateLock) {
                false
            } else {
                request.isPrivate?.let { !it } ?: playlist.isPublic
            },
            songCount = songs.size,
        )
        val obj = raw as? JsonObject ?: return PlaylistWithSongs(fallbackPlaylist, songs.toImmutableList())
        val sheetObj = (obj["playlist"] as? JsonObject) ?: (obj["sheetItem"] as? JsonObject) ?: obj
        val mappedPlaylist = if (sheetObj.str("id") != null || sheetObj.str("title") != null || sheetObj.str("name") != null) {
            mapper.mapPlaylist(
                serverId = serverId,
                raw = sheetObj,
                isTopList = playlist.isSmart,
                isReadOnly = playlist.isReadOnly,
                fallback = fallbackPlaylist,
            ) ?: fallbackPlaylist
        } else {
            fallbackPlaylist
        }
        val mappedSongs = ((obj["songs"] as? JsonArray) ?: (obj["musicList"] as? JsonArray) ?: (obj["data"] as? JsonArray))
            ?.mapIndexedNotNull { idx, elem ->
                (elem as? JsonObject)?.let { mapper.mapSong(serverId, it, defaultTrackNumber = idx + 1) }
            }
            ?.toImmutableList()
            ?: songs.toImmutableList()
        return PlaylistWithSongs(
            playlist = mappedPlaylist.copy(songCount = mappedSongs.size),
            songs = mappedSongs,
        )
    }

    suspend fun removeSongsFromPlaylistWithIndexes(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        songs: List<Song>,
        songIndexes: List<Int>,
        codeBundle: PluginCodeBundle? = null,
    ) {
        if (songs.isEmpty() && songIndexes.isEmpty()) return
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.REMOVE_SONGS_FROM_PLAYLIST,
            args = buildJsonArray {
                add(payloadCodec.restorePlaylistPayload(playlist))
                add(buildJsonArray { songs.forEach { add(payloadCodec.restoreSongPayload(it)) } })
                if (songIndexes.isNotEmpty()) {
                    add(
                        buildJsonObject {
                            put("songIndexes", buildJsonArray { songIndexes.forEach { add(JsonPrimitive(it)) } })
                        },
                    )
                }
            },
            codeBundle = codeBundle,
        )
        invoker.assertMutationSucceeded(raw, methodName = "removeSongsFromPlaylist")
    }
}
