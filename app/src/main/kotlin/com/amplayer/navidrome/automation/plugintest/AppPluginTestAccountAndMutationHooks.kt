package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.missingSeedOutcome
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.reconstructPlaylist
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.reconstructSong
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.toProducedEntity
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionOutcome
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionRequest
import com.amplayer.navidrome.core.automation.plugintest.PluginTestProducedEntity
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPlaylistMetadataPatch
import com.amplayer.navidrome.core.source.PluginPlaylistReplaceRequest
import com.amplayer.navidrome.core.source.PluginSavePlayQueueRequest
import com.amplayer.navidrome.core.source.PluginScrobbleItem
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.PluginTrafficBudgetTracker
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleEventType
import com.amplayer.navidrome.core.source.ScrobbleMediaType
import com.amplayer.navidrome.core.source.ScrobbleSourceContext
import com.amplayer.navidrome.core.source.ScrobbleSourceType
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory

/**
 * Executes the 30 authentication, account library read, share management, scrobble, and authorized
 * account/playlist mutation primary plugin hooks against real host [MusicSource] and [PluginManager].
 */
internal object AppPluginTestAccountAndMutationHooks {

    val SUPPORTED_HOOKS: Set<String> = setOf(
        // Authentication (4)
        "getAuthStatus",
        "logout",
        "qrAuth.createQr",
        "qrAuth.pollQr",
        // Account library reads & share listing (12)
        "getUserPlaylists",
        "getUserLikedSongs",
        "getUserLikedSongIds",
        "getUserSavedAlbums",
        "getUserFollowedArtists",
        "getUserRecentSongs",
        "getDailyRecommendSongs",
        "getDailyRecommendPlaylists",
        "getPersonalFm",
        "getPlayQueue",
        "checkCollectionSaved",
        "listShares",
        // Account, scrobble, share & playlist mutations (14)
        "setSongLiked",
        "setSongRating",
        "savePlayQueue",
        "setCollectionSaved",
        "createPlaylist",
        "deletePlaylist",
        "addSongsToPlaylist",
        "removeSongsFromPlaylist",
        "renamePlaylist",
        "reorderPlaylistTracks",
        "scrobble",
        "updatePlaylistMetadata",
        "replacePlaylistTracks",
        "deleteShare",
    )

    suspend fun execute(
        pluginId: String,
        source: MusicSource?,
        serverId: ServerId,
        pluginManager: PluginManager?,
        request: PluginTestHookExecutionRequest,
        budgetTracker: PluginTrafficBudgetTracker,
        startMonoMs: Long,
        nowMonoMs: () -> Long,
    ): PluginTestHookExecutionOutcome? {
        val elapsed: () -> Long = { (nowMonoMs() - startMonoMs).coerceAtLeast(0L) }
        val page = request.params["page"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1

        // Auth hooks delegate directly to PluginManager so account state remains synchronized.
        when (request.hookName) {
            "getAuthStatus" -> {
                val mgr = pluginManager ?: return unavailableOutcome("PluginManager", elapsed())
                val state = mgr.refreshAuthStatus(pluginId).getOrThrow()
                return okOutcome(
                    budgetTracker,
                    elapsed(),
                    "loggedIn=${state.loggedIn}, hasAccount=${state.account != null}",
                    entityCount = if (state.loggedIn) 1 else 0,
                )
            }
            "logout" -> {
                val mgr = pluginManager ?: return unavailableOutcome("PluginManager", elapsed())
                val state = mgr.logoutPlugin(pluginId).getOrThrow()
                return okOutcome(budgetTracker, elapsed(), "loggedIn=${state.loggedIn}")
            }
            "qrAuth.createQr" -> {
                val mgr = pluginManager ?: return unavailableOutcome("PluginManager", elapsed())
                val session = mgr.startQrLogin(pluginId).getOrThrow()
                val emitted = listOf(
                    PluginTestProducedEntity(
                        kind = PluginTestEntityKind.QR_SESSION,
                        entityId = session.key,
                        title = "qr_session",
                    ),
                )
                return okOutcome(budgetTracker, elapsed(), "qrSessionCreated=true, expiresInSec=${session.expiresInSec}", 1, emitted)
            }
            "qrAuth.pollQr" -> {
                val mgr = pluginManager ?: return unavailableOutcome("PluginManager", elapsed())
                val key = request.resolvedEntity?.entityId
                    ?: request.params["key"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return missingSeedOutcome("qrAuth.pollQr", "key")
                val poll = mgr.pollQrLogin(pluginId, key).getOrThrow()
                return okOutcome(budgetTracker, elapsed(), "qrStatus=${poll.status.name}")
            }
        }

        val activeSource = source ?: return unavailableOutcome("MusicSource", elapsed())
        return when (request.hookName) {
            "getUserPlaylists" -> {
                val res = activeSource.getUserPlaylists(page).getOrThrow()
                val emitted = buildList {
                    res.likedPlaylist?.let { add(it.toProducedEntity()) }
                    addAll(res.created.map { it.toProducedEntity() })
                    addAll(res.subscribed.map { it.toProducedEntity() })
                }
                okOutcome(budgetTracker, elapsed(), "created=${res.created.size}, subscribed=${res.subscribed.size}, isEnd=${res.isEnd}", emitted.size, emitted)
            }
            "getUserLikedSongs" -> {
                val res = activeSource.getUserLikedSongs(page).getOrThrow()
                val emitted = res.items.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "likedSongs=${emitted.size}, isEnd=${res.isEnd}", emitted.size, emitted)
            }
            "getUserLikedSongIds" -> {
                val ids = activeSource.getUserLikedSongIds().getOrThrow()
                okOutcome(budgetTracker, elapsed(), "likedSongIds=${ids.size}", ids.size)
            }
            "getUserSavedAlbums" -> {
                val res = activeSource.getUserSavedAlbums(page).getOrThrow()
                val emitted = res.items.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "savedAlbums=${emitted.size}, isEnd=${res.isEnd}", emitted.size, emitted)
            }
            "getUserFollowedArtists" -> {
                val res = activeSource.getUserFollowedArtists(page).getOrThrow()
                val emitted = res.items.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "followedArtists=${emitted.size}, isEnd=${res.isEnd}", emitted.size, emitted)
            }
            "getUserRecentSongs" -> {
                val limit = request.params["limit"]?.toIntOrNull()?.coerceIn(1, 200) ?: 50
                val songs = activeSource.getUserRecentSongs(limit).getOrThrow()
                val emitted = songs.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "recentSongs=${emitted.size}", emitted.size, emitted)
            }
            "getDailyRecommendSongs" -> {
                val res = activeSource.getDailyRecommendSongs().getOrThrow()
                val emitted = res.songs.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "dailySongs=${emitted.size}", emitted.size, emitted)
            }
            "getDailyRecommendPlaylists" -> {
                val playlists = activeSource.getDailyRecommendPlaylists().getOrThrow()
                val emitted = playlists.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "dailyPlaylists=${emitted.size}", emitted.size, emitted)
            }
            "getPersonalFm" -> {
                val songs = activeSource.getPersonalFm().getOrThrow()
                val emitted = songs.map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "fmSongs=${emitted.size}", emitted.size, emitted)
            }
            "getPlayQueue" -> {
                val queue = activeSource.getPlayQueue().getOrThrow()
                val emitted = queue?.entries.orEmpty().map { it.toProducedEntity() }
                okOutcome(budgetTracker, elapsed(), "hasQueue=${queue != null}, entries=${emitted.size}", emitted.size, emitted)
            }
            "checkCollectionSaved" -> {
                val type = resolveCollectionType(request)
                val targetId = request.resolvedEntity?.entityId ?: request.params["targetId"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return missingSeedOutcome("checkCollectionSaved", "targetId")
                val saved = activeSource.checkCollectionSaved(type, targetId, request.resolvedEntity?.sourcePayloadJson).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "type=${type.wireKey}, saved=$saved", if (saved) 1 else 0)
            }
            "setSongLiked" -> {
                val song = reconstructSong(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("setSongLiked", "songId")
                val liked = !request.params["liked"].equals("false", ignoreCase = true)
                val ok = activeSource.setSongLiked(song, liked).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "songId=${song.id}, liked=$liked, ok=$ok", if (ok) 1 else 0)
            }
            "setSongRating" -> {
                val song = reconstructSong(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("setSongRating", "songId")
                val rating = (request.params["rating"]?.toIntOrNull() ?: 5).coerceIn(0, 5)
                val ok = activeSource.setSongRating(song, rating).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "songId=${song.id}, rating=$rating, ok=$ok", if (ok) 1 else 0)
            }
            "savePlayQueue" -> {
                val song = reconstructSong(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("savePlayQueue", "songId")
                val positionMs = request.params["positionMs"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                val ok = activeSource.savePlayQueue(
                    PluginSavePlayQueueRequest(songs = listOf(song), currentIndex = 0, currentSongId = song.id, positionMs = positionMs),
                ).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "saved=$ok, count=1", if (ok) 1 else 0)
            }
            "setCollectionSaved" -> {
                val type = resolveCollectionType(request)
                val targetId = request.resolvedEntity?.entityId ?: request.params["targetId"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return missingSeedOutcome("setCollectionSaved", "targetId")
                val saved = !request.params["saved"].equals("false", ignoreCase = true)
                val ok = activeSource.setCollectionSaved(type, targetId, saved, request.resolvedEntity?.sourcePayloadJson).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "type=${type.wireKey}, saved=$saved, ok=$ok", if (ok) 1 else 0)
            }
            "createPlaylist" -> {
                val title = request.params["title"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: request.params["name"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return missingSeedOutcome("createPlaylist", "title")
                val isPrivate = !request.params["isPrivate"].equals("false", ignoreCase = true)
                val created = activeSource.createPlaylist(
                    PluginPlaylistCreateRequest(title = title, description = request.params["description"]?.trim(), isPrivate = isPrivate),
                ).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "createdPlaylist=${created.id}", 1, listOf(created.toProducedEntity()))
            }
            "deletePlaylist" -> {
                val playlist = reconstructPlaylist(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("deletePlaylist", "playlistId")
                activeSource.deletePlaylist(playlist).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "deletedPlaylist=${playlist.id}", 1)
            }
            "addSongsToPlaylist" -> {
                val playlist = reconstructPlaylist(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("addSongsToPlaylist", "playlistId")
                val song = reconstructSong(serverId, request.secondaryEntity, request.params)
                    ?: return missingSeedOutcome("addSongsToPlaylist", "secondaryEntityRef/songId")
                activeSource.addSongsToPlaylist(playlist, listOf(song)).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "playlist=${playlist.id}, added=1", 1)
            }
            "removeSongsFromPlaylist" -> {
                val playlist = reconstructPlaylist(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("removeSongsFromPlaylist", "playlistId")
                val song = reconstructSong(serverId, request.secondaryEntity, request.params)
                    ?: return missingSeedOutcome("removeSongsFromPlaylist", "secondaryEntityRef/songId")
                activeSource.removeSongsFromPlaylist(playlist, listOf(song)).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "playlist=${playlist.id}, removed=1", 1)
            }
            "renamePlaylist" -> {
                val playlist = reconstructPlaylist(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("renamePlaylist", "playlistId")
                val newTitle = request.params["newTitle"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return missingSeedOutcome("renamePlaylist", "newTitle")
                val renamed = activeSource.renamePlaylist(playlist, newTitle).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "renamedPlaylist=${renamed.id}", 1, listOf(renamed.toProducedEntity()))
            }
            "reorderPlaylistTracks" -> {
                val playlist = reconstructPlaylist(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("reorderPlaylistTracks", "playlistId")
                val fromIndex = request.params["fromIndex"]?.toIntOrNull()
                    ?: return missingSeedOutcome("reorderPlaylistTracks", "fromIndex")
                val toIndex = request.params["toIndex"]?.toIntOrNull()
                    ?: return missingSeedOutcome("reorderPlaylistTracks", "toIndex")
                activeSource.reorderPlaylistTracks(playlist, fromIndex, toIndex).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "playlist=${playlist.id}, reordered=$fromIndex->$toIndex", 1)
            }
            "scrobble" -> {
                val song = reconstructSong(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("scrobble", "songId")
                val submission = !request.params["submission"].equals("false", ignoreCase = true)
                val sourceContext = request.params["sourceType"]?.let { rawType ->
                    ScrobbleSourceType.fromWireKey(rawType)?.let { type ->
                        ScrobbleSourceContext(
                            type = type,
                            sourceId = request.params["sourceId"]?.trim()?.takeIf { it.isNotEmpty() },
                            title = request.params["sourceTitle"]?.trim()?.takeIf { it.isNotEmpty() },
                        )
                    }
                }
                val item = PluginScrobbleItem(
                    song = song,
                    playedAtEpochMs = request.params["playedAtEpochMs"]?.toLongOrNull(),
                    startedAtEpochMs = request.params["startedAtEpochMs"]?.toLongOrNull(),
                    endedAtEpochMs = request.params["endedAtEpochMs"]?.toLongOrNull(),
                    playedDurationMs = request.params["playedDurationMs"]?.toLongOrNull(),
                    durationMs = request.params["durationMs"]?.toLongOrNull(),
                    startPositionMs = request.params["startPositionMs"]?.toLongOrNull(),
                    endPositionMs = request.params["endPositionMs"]?.toLongOrNull(),
                    playbackSpeed = request.params["playbackSpeed"]?.toFloatOrNull(),
                    endReason = ScrobbleEndReason.fromWireKey(request.params["endReason"]),
                    eventType = ScrobbleEventType.fromWireKey(request.params["eventType"]),
                    mediaType = ScrobbleMediaType.fromWireKey(request.params["mediaType"]),
                    sourceContext = sourceContext,
                    isOfflinePlayback = request.params["isOfflinePlayback"]?.let { it.equals("true", ignoreCase = true) },
                )
                val ok = activeSource.scrobble(
                    PluginScrobbleRequest(items = listOf(item), submission = submission),
                ).getOrThrow()
                okOutcome(
                    budgetTracker,
                    elapsed(),
                    "songId=${song.id}, submission=$submission, eventType=${item.eventType?.wireKey ?: "default"}, ok=$ok",
                    if (ok) 1 else 0,
                )
            }
            "updatePlaylistMetadata" -> {
                val playlist = reconstructPlaylist(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("updatePlaylistMetadata", "playlistId")
                val title = request.params["title"]?.trim()?.takeIf { it.isNotEmpty() }
                val description = request.params["description"]?.trim()
                val isPrivate = request.params["isPrivate"]?.let { !it.equals("false", ignoreCase = true) }
                val patch = PluginPlaylistMetadataPatch(
                    title = title ?: if (description == null && isPrivate == null) playlist.name else null,
                    description = description,
                    isPrivate = isPrivate,
                )
                val updated = activeSource.updatePlaylistMetadata(playlist, patch).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "updatedPlaylist=${updated.id}", 1, listOf(updated.toProducedEntity()))
            }
            "replacePlaylistTracks" -> {
                val playlist = reconstructPlaylist(serverId, request.resolvedEntity, request.params)
                    ?: return missingSeedOutcome("replacePlaylistTracks", "playlistId")
                val song = reconstructSong(serverId, request.secondaryEntity, request.params)
                    ?: return missingSeedOutcome("replacePlaylistTracks", "secondaryEntityRef/songId")
                val enforceLock = request.params["enforcePrivateLock"].equals("true", ignoreCase = true)
                val replaced = activeSource.replacePlaylistTracks(
                    playlist = playlist,
                    songs = listOf(song),
                    request = PluginPlaylistReplaceRequest(enforcePrivateLock = enforceLock),
                ).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "playlist=${replaced.playlist.id}, tracks=${replaced.songs.size}", replaced.songs.size)
            }
            "listShares" -> {
                val shares = activeSource.listShares().getOrThrow()
                okOutcome(budgetTracker, elapsed(), "shares=${shares.size}", shares.size)
            }
            "deleteShare" -> {
                val shareId = request.params["shareId"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: request.resolvedEntity?.entityId
                    ?: return missingSeedOutcome("deleteShare", "shareId")
                val ok = activeSource.deleteShare(shareId).getOrThrow()
                okOutcome(budgetTracker, elapsed(), "deletedShare=$shareId, ok=$ok", if (ok) 1 else 0)
            }
            else -> null
        }
    }

    private fun resolveCollectionType(request: PluginTestHookExecutionRequest): PluginCollectionType =
        PluginCollectionType.fromWireKey(request.params["collectionType"] ?: request.params["type"])
            ?: when (request.resolvedEntity?.kind) {
                PluginTestEntityKind.ALBUM -> PluginCollectionType.ALBUM
                PluginTestEntityKind.ARTIST -> PluginCollectionType.ARTIST
                PluginTestEntityKind.PODCAST -> PluginCollectionType.PODCAST
                else -> PluginCollectionType.PLAYLIST
            }

    private fun unavailableOutcome(component: String, durationMs: Long): PluginTestHookExecutionOutcome =
        PluginTestHookExecutionOutcome(
            ok = false,
            actual = "$component is unavailable for this plugin",
            durationMs = durationMs,
            failedStage = "dependency_unavailable",
            rootCauseCategory = PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE,
        )

    private fun okOutcome(
        budgetTracker: PluginTrafficBudgetTracker,
        durationMs: Long,
        actual: String,
        entityCount: Int? = null,
        emitted: List<PluginTestProducedEntity> = emptyList(),
    ): PluginTestHookExecutionOutcome = PluginTestHookExecutionOutcome(
        ok = true,
        actual = actual,
        durationMs = durationMs,
        httpRequestCount = budgetTracker.httpRequestsUsed(),
        entityCount = entityCount,
        emittedEntities = emitted,
    )
}
