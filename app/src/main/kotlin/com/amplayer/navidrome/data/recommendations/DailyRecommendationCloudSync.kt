package com.amplayer.navidrome.data.recommendations

import android.content.Context
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.database.recommendations.RecommendationSnapshot
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.network.ServerUrlNormalizer
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPlaylistMetadataPatch
import com.amplayer.navidrome.core.source.PluginPlaylistReplaceRequest
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal fun isHiddenSystemRecommendationPlaylist(playlist: Playlist): Boolean =
    isHiddenSystemRecommendationPlaylistName(playlist.name)

internal fun isHiddenSystemRecommendationPlaylistName(name: String): Boolean =
    name == DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME ||
        name == DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME

@Serializable
internal data class DailyRecommendationCloudComment(
    val day: Int,
    val tz: String,
    val alg: Int,
    val ord: Int = 0,
    val gen: String,
    val at: Long,
)

@Serializable
internal data class PendingDailyPublishRecord(
    val serverId: String,
    val folderKey: String,
    val day: Long,
    val manualOrdinal: Int,
    val algorithmVersion: Int,
    val songIds: List<String>,
    val generatedAtMs: Long,
    val zoneId: String,
)

internal interface DailyRecommendationPendingSyncStore {
    suspend fun addPendingDislike(serverId: ServerId, songId: String)
    suspend fun getPendingDislikes(serverId: ServerId): Set<String>
    suspend fun removePendingDislikes(serverId: ServerId, songIds: Collection<String>)
    suspend fun savePendingPublish(record: PendingDailyPublishRecord)
    suspend fun getPendingPublish(serverId: ServerId, day: Long): PendingDailyPublishRecord?
    suspend fun clearPendingPublish(serverId: ServerId, day: Long)
}

internal class InMemoryDailyRecommendationPendingSyncStore : DailyRecommendationPendingSyncStore {
    private val lock = Mutex()
    private val dislikesByServer = mutableMapOf<String, LinkedHashSet<String>>()
    private val publishesByServerDay = mutableMapOf<Pair<String, Long>, PendingDailyPublishRecord>()

    override suspend fun addPendingDislike(serverId: ServerId, songId: String) {
        if (songId.isBlank()) return
        lock.withLock {
            dislikesByServer.getOrPut(serverId.value) { LinkedHashSet() }.add(songId)
        }
    }

    override suspend fun getPendingDislikes(serverId: ServerId): Set<String> = lock.withLock {
        dislikesByServer[serverId.value]?.toSet().orEmpty()
    }

    override suspend fun removePendingDislikes(serverId: ServerId, songIds: Collection<String>) {
        if (songIds.isEmpty()) return
        lock.withLock {
            val current = dislikesByServer[serverId.value] ?: return
            current.removeAll(songIds.toSet())
            if (current.isEmpty()) {
                dislikesByServer.remove(serverId.value)
            }
        }
    }

    override suspend fun savePendingPublish(record: PendingDailyPublishRecord) {
        if (record.songIds.isEmpty()) return
        lock.withLock {
            publishesByServerDay[record.serverId to record.day] = record
        }
    }

    override suspend fun getPendingPublish(serverId: ServerId, day: Long): PendingDailyPublishRecord? = lock.withLock {
        publishesByServerDay[serverId.value to day]
    }

    override suspend fun clearPendingPublish(serverId: ServerId, day: Long) {
        lock.withLock {
            publishesByServerDay.remove(serverId.value to day)
        }
    }
}

private class SharedPrefsDailyRecommendationPendingSyncStore(
    private val context: Context,
    private val json: Json,
) : DailyRecommendationPendingSyncStore {
    private val lock = Mutex()
    private val stringListSerializer = ListSerializer(String.serializer())
    private val publishMapSerializer = MapSerializer(Long.serializer(), PendingDailyPublishRecord.serializer())

    private fun prefs() = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private fun dislikesKey(serverId: ServerId) = "pending_dislikes_${serverId.value}"
    private fun publishesKey(serverId: ServerId) = "pending_publish_${serverId.value}"

    override suspend fun addPendingDislike(serverId: ServerId, songId: String) {
        if (songId.isBlank()) return
        lock.withLock {
            withContext(Dispatchers.IO) {
                val p = prefs()
                val current = readDislikesLocked(p, serverId).toMutableSet()
                if (current.add(songId)) {
                    p.edit().putString(
                        dislikesKey(serverId),
                        json.encodeToString(stringListSerializer, current.toList()),
                    ).apply()
                }
            }
        }
    }

    override suspend fun getPendingDislikes(serverId: ServerId): Set<String> = lock.withLock {
        withContext(Dispatchers.IO) {
            readDislikesLocked(prefs(), serverId)
        }
    }

    override suspend fun removePendingDislikes(serverId: ServerId, songIds: Collection<String>) {
        if (songIds.isEmpty()) return
        lock.withLock {
            withContext(Dispatchers.IO) {
                val p = prefs()
                val current = readDislikesLocked(p, serverId).toMutableSet()
                if (current.removeAll(songIds.toSet())) {
                    val editor = p.edit()
                    if (current.isEmpty()) {
                        editor.remove(dislikesKey(serverId))
                    } else {
                        editor.putString(
                            dislikesKey(serverId),
                            json.encodeToString(stringListSerializer, current.toList()),
                        )
                    }
                    editor.apply()
                }
            }
        }
    }

    override suspend fun savePendingPublish(record: PendingDailyPublishRecord) {
        if (record.songIds.isEmpty()) return
        val serverId = ServerId(record.serverId)
        lock.withLock {
            withContext(Dispatchers.IO) {
                val p = prefs()
                val map = readPublishesLocked(p, serverId).toMutableMap()
                map[record.day] = record
                // Retain only the latest 7 days per server so preferences stay bounded.
                val trimmed = map.entries
                    .sortedByDescending { it.key }
                    .take(MAX_RETAINED_PENDING_DAYS)
                    .associate { it.key to it.value }
                p.edit().putString(
                    publishesKey(serverId),
                    json.encodeToString(publishMapSerializer, trimmed),
                ).apply()
            }
        }
    }

    override suspend fun getPendingPublish(serverId: ServerId, day: Long): PendingDailyPublishRecord? = lock.withLock {
        withContext(Dispatchers.IO) {
            readPublishesLocked(prefs(), serverId)[day]
        }
    }

    override suspend fun clearPendingPublish(serverId: ServerId, day: Long) {
        lock.withLock {
            withContext(Dispatchers.IO) {
                val p = prefs()
                val map = readPublishesLocked(p, serverId).toMutableMap()
                if (map.remove(day) != null) {
                    val editor = p.edit()
                    if (map.isEmpty()) {
                        editor.remove(publishesKey(serverId))
                    } else {
                        editor.putString(
                            publishesKey(serverId),
                            json.encodeToString(publishMapSerializer, map),
                        )
                    }
                    editor.apply()
                }
            }
        }
    }

    private fun readDislikesLocked(
        prefs: android.content.SharedPreferences,
        serverId: ServerId,
    ): LinkedHashSet<String> {
        val raw = prefs.getString(dislikesKey(serverId), null) ?: return LinkedHashSet()
        return runCatching {
            json.decodeFromString(stringListSerializer, raw)
                .filter(String::isNotBlank)
                .toCollection(LinkedHashSet())
        }.getOrDefault(LinkedHashSet())
    }

    private fun readPublishesLocked(
        prefs: android.content.SharedPreferences,
        serverId: ServerId,
    ): Map<Long, PendingDailyPublishRecord> {
        val raw = prefs.getString(publishesKey(serverId), null) ?: return emptyMap()
        return runCatching {
            json.decodeFromString(publishMapSerializer, raw)
        }.getOrDefault(emptyMap())
    }

    companion object {
        private const val PREFS_NAME = "weilox_daily_reco_sync"
        private const val MAX_RETAINED_PENDING_DAYS = 7
    }
}

internal fun interface RecommendationServerSignalRefresher {
    suspend fun refresh(serverId: ServerId, force: Boolean): Int
}

internal interface DailyRecommendationSyncStore {
    suspend fun adoptRemoteSnapshot(
        serverId: ServerId,
        folderKey: String,
        calendarDay: Int,
        manualOrdinal: Int,
        algorithmVersion: Int,
        songs: List<Song>,
        nowMs: Long,
    ): RecommendationSnapshot?

    suspend fun mergeRemoteDislikes(
        serverId: ServerId,
        songIds: Collection<String>,
        nowMs: Long,
    ): Int

    suspend fun listDislikedSongIds(serverId: ServerId): Set<String>
}

internal data class RemoteAdoptOutcome(
    val adoptedSnapshot: RecommendationSnapshot? = null,
    val existingPlaylistId: String? = null,
    val remoteComment: DailyRecommendationCloudComment? = null,
)

internal sealed interface PublishVerifyOutcome {
    data object Skipped : PublishVerifyOutcome
    data class Published(val playlistId: String) : PublishVerifyOutcome
    data class AdoptedPeer(
        val playlistId: String,
        val snapshot: RecommendationSnapshot?,
        val peerComment: DailyRecommendationCloudComment,
    ) : PublishVerifyOutcome
}

@Singleton
internal class DailyRecommendationCloudSync internal constructor(
    private val sourceRegistry: SourceRegistry,
    private val syncStore: DailyRecommendationSyncStore,
    private val signalRefresher: RecommendationServerSignalRefresher,
    private val deviceTagProvider: suspend () -> String,
    private val pendingStore: DailyRecommendationPendingSyncStore = InMemoryDailyRecommendationPendingSyncStore(),
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        sourceRegistry: SourceRegistry,
        store: DailyRecommendationStore,
        libraryRepository: LibraryRepository,
    ) : this(
        sourceRegistry = sourceRegistry,
        syncStore = object : DailyRecommendationSyncStore {
            override suspend fun adoptRemoteSnapshot(
                serverId: ServerId, folderKey: String, calendarDay: Int, manualOrdinal: Int,
                algorithmVersion: Int, songs: List<Song>, nowMs: Long,
            ): RecommendationSnapshot? = store.adoptRemoteSnapshot(
                serverId, folderKey, calendarDay, manualOrdinal, algorithmVersion, songs, nowMs,
            )
            override suspend fun mergeRemoteDislikes(serverId: ServerId, songIds: Collection<String>, nowMs: Long): Int =
                store.mergeRemoteDislikes(serverId, songIds, nowMs)
            override suspend fun listDislikedSongIds(serverId: ServerId): Set<String> = store.listDislikedSongIds(serverId)
        },
        signalRefresher = RecommendationServerSignalRefresher { serverId, force ->
            libraryRepository.refreshRecommendationServerSignals(serverId, force)
        },
        deviceTagProvider = { loadOrCreateDeviceTag(context) },
        pendingStore = SharedPrefsDailyRecommendationPendingSyncStore(context, commentJson),
    )

    fun canSync(server: ServerConfig): Boolean {
        if (server.isLocalFolder || server.id.isLocalFolderId) return false
        val caps = sourceRegistry.capabilitiesFor(server.id) ?: return false
        return caps.supportsCloudRecoSync()
    }

    private fun ServerConfig.hasCloudSyncAccount(): Boolean =
        canSync(this) && (isPlugin || username.isNotBlank())

    suspend fun fetchAccountPlaylists(server: ServerConfig): List<Playlist>? {
        if (!server.hasCloudSyncAccount()) return null
        return withTimeoutOrNull(PLAYLIST_LIST_TIMEOUT_MS) {
            runSuspendCatching { loadAccountPlaylists(server) }.getOrNull()
        }
    }

    private suspend fun loadAccountPlaylists(server: ServerConfig): List<Playlist> {
        val page = sourceRegistry.getUserPlaylists(server.id, page = 1).getOrThrow()
        return if (server.username.isBlank()) page.created else page.created + page.subscribed
    }

    internal fun findOwnedSystemPlaylistFor(playlists: List<Playlist>, server: ServerConfig, name: String): Playlist? =
        if (server.username.isNotBlank()) {
            findOwnedSystemPlaylist(playlists, server.username, name)
        } else {
            playlists.firstOrNull { it.name == name && !it.isPublic }
        }

    private suspend fun lockBackAndThrowPrivacy(serverId: ServerId, playlist: Playlist, message: String): Nothing {
        withContext(NonCancellable) {
            runSuspendCatching {
                sourceRegistry.updatePlaylistMetadata(serverId, playlist, PluginPlaylistMetadataPatch(isPrivate = true))
            }
        }
        throw PlaylistPrivacyException(playlist.id, message)
    }

    private suspend fun loadPrivatePlaylistDetail(serverId: ServerId, playlistId: String): PlaylistWithSongs =
        sourceRegistry.getPlaylistDetail(serverId, playlistStub(serverId, playlistId), page = 1)
            .getOrThrow().toPlaylistWithSongs()

    private fun playlistStub(serverId: ServerId, playlistId: String, name: String = playlistId): Playlist =
        Playlist(id = playlistId, serverId = serverId, name = name, isPublic = false)

    private fun songStubs(serverId: ServerId, songIds: List<String>): List<Song> =
        songIds.map { Song(id = it, serverId = serverId, title = it, displayArtist = "") }

    private suspend fun updatePrivateMetadata(
        serverId: ServerId,
        playlist: Playlist,
        comment: String?,
    ): Playlist {
        val caps = sourceRegistry.capabilitiesFor(serverId) ?: return playlist
        if (!caps.supportsPlaylistMetadataUpdate) return playlist
        val updated = sourceRegistry.updatePlaylistMetadata(
            serverId = serverId,
            playlist = playlist,
            patch = PluginPlaylistMetadataPatch(description = comment, isPrivate = true),
        ).getOrThrow()
        if (updated.isPublic) {
            lockBackAndThrowPrivacy(serverId, updated, "Playlist became public after metadata update.")
        }
        return updated
    }

    /**
     * Persists a dislike recorded while offline so the next online sync removes it from
     * `WeiloX·每日推荐` and appends it to `WeiloX·不推荐`.
     */
    suspend fun enqueueOfflineDislike(server: ServerConfig, songId: String) {
        if (!server.hasCloudSyncAccount() || songId.isBlank()) return
        pendingStore.addPendingDislike(server.id, songId)
    }

    /**
     * Persists a daily refresh publish marker created while offline, retaining only the latest
     * snapshot per `(serverId, day)`.
     */
    suspend fun enqueueOfflinePublish(
        server: ServerConfig, scope: DailyScope, day: Long, manualOrdinal: Int,
        algorithmVersion: Int, songs: List<Song>, nowMs: Long, zoneId: ZoneId,
    ) {
        if (!server.hasCloudSyncAccount() || scope.local) return
        val songIds = songs.asSequence().filter { it.serverId == server.id && it.id.isNotBlank() }
            .map(Song::id).distinct().toList()
        if (songIds.isEmpty()) return
        pendingStore.savePendingPublish(
            PendingDailyPublishRecord(server.id.value, scope.folderKey, day, manualOrdinal, algorithmVersion, songIds, nowMs, zoneId.id),
        )
    }

    /**
     * Replays any persisted offline dislikes and pending daily publish markers as soon as the
     * device regains connectivity. Returns immediately with zero network calls when nothing is queued.
     */
    suspend fun flushPendingOfflineSync(server: ServerConfig, scope: DailyScope, day: Long, nowMs: Long): Boolean {
        if (!server.hasCloudSyncAccount() || scope.local) return false
        val hasDislikes = pendingStore.getPendingDislikes(server.id).isNotEmpty()
        val hasPublish = pendingStore.getPendingPublish(server.id, day)?.folderKey == scope.folderKey
        if (!hasDislikes && !hasPublish) return false

        val playlists = fetchAccountPlaylists(server) ?: return false
        if (hasDislikes) {
            syncSignalsAndDislikes(server, nowMs, forceSignalRefresh = false, preloadedPlaylists = playlists)
        }
        if (hasPublish) {
            tryAdoptRemoteDailySnapshot(server, scope, day, localOrdinal = 0, nowMs = nowMs, preloadedPlaylists = playlists)
        }
        return true
    }

    /**
     * Best-effort server signal refresh + bidirectional sync of the hidden dislike playlist.
     * Replays any persisted offline dislikes first (including removing them from `WeiloX·每日推荐`),
     * while preserving every privacy lock. Failures and timeouts are absorbed so recommendation
     * generation can proceed offline.
     */
    suspend fun syncSignalsAndDislikes(
        server: ServerConfig,
        nowMs: Long,
        forceSignalRefresh: Boolean = false,
        preloadedPlaylists: List<Playlist>? = null,
    ) {
        if (!server.hasCloudSyncAccount()) return
        withTimeoutOrNull(SIGNAL_SYNC_TIMEOUT_MS) {
            runSuspendCatching { signalRefresher.refresh(server.id, forceSignalRefresh) }
        }
        withTimeoutOrNull(DISLIKE_SYNC_TIMEOUT_MS) {
            runSuspendCatching {
                val pendingDislikes = pendingStore.getPendingDislikes(server.id)
                val playlists = preloadedPlaylists ?: loadAccountPlaylists(server)

                if (pendingDislikes.isNotEmpty()) {
                    val recoPlaylist = findOwnedSystemPlaylistFor(playlists, server, DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME)
                    if (recoPlaylist != null) {
                        val recoDetail = loadPrivatePlaylistDetail(server.id, recoPlaylist.id)
                        if (!recoDetail.playlist.isPublic) {
                            val pairs = recoDetail.songs.mapIndexedNotNull { idx, song ->
                                if (song.id in pendingDislikes) idx to song else null
                            }
                            if (pairs.isNotEmpty()) {
                                sourceRegistry.removeSongsFromPlaylist(
                                    server.id, recoDetail.playlist, pairs.map { it.second }, pairs.map { it.first },
                                ).getOrThrow()
                                updatePrivateMetadata(server.id, recoDetail.playlist, comment = null)
                            }
                        }
                    }
                }

                val dislikePlaylist = findOwnedSystemPlaylistFor(playlists, server, DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME)
                if (dislikePlaylist != null) {
                    val detail = loadPrivatePlaylistDetail(server.id, dislikePlaylist.id)
                    if (detail.playlist.isPublic) return@runSuspendCatching
                    val remoteIds = detail.songs.asSequence().filter { it.serverId == server.id && it.id.isNotBlank() }
                        .map(Song::id).toCollection(LinkedHashSet())
                    if (remoteIds.isNotEmpty()) syncStore.mergeRemoteDislikes(server.id, remoteIds, nowMs)
                    val localIds = LinkedHashSet<String>().apply {
                        addAll(syncStore.listDislikedSongIds(server.id))
                        addAll(pendingDislikes)
                    }
                    val missingOnRemote = localIds.filter { it.isNotBlank() && it !in remoteIds }
                    if (missingOnRemote.isNotEmpty()) {
                        sourceRegistry.addSongsToPlaylist(server.id, detail.playlist, songStubs(server.id, missingOnRemote)).getOrThrow()
                        updatePrivateMetadata(server.id, detail.playlist, comment = null)
                    }
                } else {
                    val localIds = LinkedHashSet<String>().apply {
                        addAll(syncStore.listDislikedSongIds(server.id))
                        addAll(pendingDislikes)
                    }.filter(String::isNotBlank)
                    if (localIds.isNotEmpty()) {
                        val created = sourceRegistry.createPlaylist(
                            server.id,
                            PluginPlaylistCreateRequest(
                                title = DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME,
                                isPrivate = true,
                                initialSongs = songStubs(server.id, localIds),
                            ),
                        ).getOrThrow()
                        if (created.isPublic) {
                            lockBackAndThrowPrivacy(server.id, created, "Created dislike playlist became public.")
                        }
                    }
                }
                if (pendingDislikes.isNotEmpty()) pendingStore.removePendingDislikes(server.id, pendingDislikes)
            }
        }
    }

    /**
     * Checks the hidden daily-recommendation playlist on the server. When an offline publish
     * marker is pending for `(serverId, day)`, prioritizes replaying it—unless the server already
     * holds a newer/authoritative snapshot for [day] (strictly higher `alg`, or equal `alg` with
     * `ord >= pending.manualOrdinal`), in which case the remote snapshot is adopted and merged
     * (excluding locally disliked tracks) and the pending marker is cleared.
     */
    suspend fun tryAdoptRemoteDailySnapshot(
        server: ServerConfig,
        scope: DailyScope,
        day: Long,
        localOrdinal: Int,
        nowMs: Long,
        preloadedPlaylists: List<Playlist>? = null,
        minAlgorithmVersion: Int = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION,
    ): RemoteAdoptOutcome {
        if (!server.hasCloudSyncAccount() || scope.local) return RemoteAdoptOutcome()
        return withTimeoutOrNull(ADOPT_TIMEOUT_MS) {
            runSuspendCatching {
                val playlists = preloadedPlaylists ?: loadAccountPlaylists(server)
                val recoPlaylist = findOwnedSystemPlaylistFor(playlists, server, DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME)
                val pending = pendingStore.getPendingPublish(server.id, day)
                    ?.takeIf { it.folderKey == scope.folderKey && it.songIds.isNotEmpty() }

                val todayYyyyMmDd = epochDayToYyyyMmDd(day)
                val (remoteMeta, scopedSongs) = if (recoPlaylist != null) {
                    val detail = loadPrivatePlaylistDetail(server.id, recoPlaylist.id)
                    if (detail.playlist.isPublic) return@runSuspendCatching RemoteAdoptOutcome()
                    val parsedMeta = parseComment(detail.playlist.comment)
                    val filteredSongs = detail.songs.filter { song ->
                        song.serverId == server.id &&
                            song.id.isNotBlank() &&
                            (scope.folderId == null || song.musicFolderId == null || song.musicFolderId == scope.folderId)
                    }
                    parsedMeta to filteredSongs
                } else {
                    null to emptyList()
                }

                if (pending != null) {
                    val dislikedIds = syncStore.listDislikedSongIds(server.id) +
                        pendingStore.getPendingDislikes(server.id)
                    val remoteBeatsPending = remoteMeta != null &&
                        remoteMeta.day == todayYyyyMmDd &&
                        scopedSongs.isNotEmpty() &&
                        (remoteMeta.alg > pending.algorithmVersion ||
                            (remoteMeta.alg == pending.algorithmVersion && remoteMeta.ord >= pending.manualOrdinal))
                    if (remoteBeatsPending) {
                        val mergedRemoteSongs = scopedSongs.filterNot { it.id in dislikedIds }
                            .ifEmpty { scopedSongs }
                        val adopted = syncStore.adoptRemoteSnapshot(
                            serverId = server.id,
                            folderKey = scope.folderKey,
                            calendarDay = remoteMeta.day,
                            manualOrdinal = remoteMeta.ord,
                            algorithmVersion = remoteMeta.alg,
                            songs = mergedRemoteSongs,
                            nowMs = nowMs,
                        )
                        pendingStore.clearPendingPublish(server.id, day)
                        return@runSuspendCatching RemoteAdoptOutcome(
                            adoptedSnapshot = adopted,
                            existingPlaylistId = recoPlaylist?.id,
                            remoteComment = remoteMeta,
                        )
                    }

                    val pendingSongIds = pending.songIds.filterNot { it in dislikedIds }
                    if (pendingSongIds.isEmpty()) {
                        pendingStore.clearPendingPublish(server.id, day)
                        return@runSuspendCatching RemoteAdoptOutcome(
                            adoptedSnapshot = null,
                            existingPlaylistId = recoPlaylist?.id,
                            remoteComment = remoteMeta,
                        )
                    }
                    val pendingZone = runSuspendCatching { ZoneId.of(pending.zoneId) }.getOrDefault(ZoneOffset.UTC)
                    return@runSuspendCatching when (
                        val outcome = publishSongIdsAndVerify(
                            server = server,
                            scope = scope,
                            day = day,
                            manualOrdinal = pending.manualOrdinal,
                            algorithmVersion = pending.algorithmVersion,
                            songIds = pendingSongIds,
                            nowMs = pending.generatedAtMs,
                            zoneId = pendingZone,
                            existingPlaylistId = recoPlaylist?.id,
                            persistOnFailure = false,
                        )
                    ) {
                        is PublishVerifyOutcome.Published -> {
                            pendingStore.clearPendingPublish(server.id, day)
                            RemoteAdoptOutcome(
                                adoptedSnapshot = null,
                                existingPlaylistId = outcome.playlistId,
                                remoteComment = remoteMeta,
                            )
                        }
                        is PublishVerifyOutcome.AdoptedPeer -> {
                            pendingStore.clearPendingPublish(server.id, day)
                            RemoteAdoptOutcome(
                                adoptedSnapshot = outcome.snapshot,
                                existingPlaylistId = outcome.playlistId,
                                remoteComment = outcome.peerComment,
                            )
                        }
                        PublishVerifyOutcome.Skipped -> RemoteAdoptOutcome(
                            adoptedSnapshot = null,
                            existingPlaylistId = recoPlaylist?.id,
                            remoteComment = remoteMeta,
                        )
                    }
                }

                if (recoPlaylist == null) return@runSuspendCatching RemoteAdoptOutcome()
                if (remoteMeta != null &&
                    remoteMeta.day == todayYyyyMmDd &&
                    remoteMeta.alg >= minAlgorithmVersion &&
                    remoteMeta.ord >= localOrdinal &&
                    scopedSongs.isNotEmpty()
                ) {
                    val adopted = syncStore.adoptRemoteSnapshot(
                        serverId = server.id,
                        folderKey = scope.folderKey,
                        calendarDay = remoteMeta.day,
                        manualOrdinal = remoteMeta.ord,
                        algorithmVersion = remoteMeta.alg,
                        songs = scopedSongs,
                        nowMs = nowMs,
                    )
                    RemoteAdoptOutcome(
                        adoptedSnapshot = adopted,
                        existingPlaylistId = recoPlaylist.id,
                        remoteComment = remoteMeta,
                    )
                } else {
                    RemoteAdoptOutcome(
                        adoptedSnapshot = null,
                        existingPlaylistId = recoPlaylist.id,
                        remoteComment = remoteMeta,
                    )
                }
            }.getOrDefault(RemoteAdoptOutcome())
        } ?: RemoteAdoptOutcome()
    }

    /**
     * Publishes locally generated songs to `WeiloX·每日推荐`, then immediately reads the playlist
     * back to converge concurrent writers deterministically (first-writer-wins by `at`, tie-broken
     * by `gen` lexicographical order; higher `ord` always wins). On transient network failure or
     * timeout, persists the latest pending publish marker per `(serverId, day)` for retry on the
     * next online sync.
     */
    suspend fun publishAndVerifyDailySnapshot(
        server: ServerConfig,
        scope: DailyScope,
        day: Long,
        manualOrdinal: Int,
        algorithmVersion: Int,
        songs: List<Song>,
        nowMs: Long,
        zoneId: ZoneId,
        existingPlaylistId: String? = null,
    ): PublishVerifyOutcome {
        if (!server.hasCloudSyncAccount() || scope.local) return PublishVerifyOutcome.Skipped
        val songIds = songs.asSequence()
            .filter { it.serverId == server.id && it.id.isNotBlank() }
            .map(Song::id)
            .distinct()
            .toList()
        if (songIds.isEmpty()) return PublishVerifyOutcome.Skipped

        return publishSongIdsAndVerify(
            server = server,
            scope = scope,
            day = day,
            manualOrdinal = manualOrdinal,
            algorithmVersion = algorithmVersion,
            songIds = songIds,
            nowMs = nowMs,
            zoneId = zoneId,
            existingPlaylistId = existingPlaylistId,
            persistOnFailure = true,
        )
    }

    private suspend fun publishSongIdsAndVerify(
        server: ServerConfig,
        scope: DailyScope,
        day: Long,
        manualOrdinal: Int,
        algorithmVersion: Int,
        songIds: List<String>,
        nowMs: Long,
        zoneId: ZoneId,
        existingPlaylistId: String?,
        persistOnFailure: Boolean,
    ): PublishVerifyOutcome {
        var privacyRefused = false
        val outcome = withTimeoutOrNull(PUBLISH_TIMEOUT_MS) {
            val attempt = runSuspendCatching {
                val localDeviceTag = deviceTagProvider().trim().ifEmpty { DEFAULT_DEVICE_TAG }
                val localMeta = DailyRecommendationCloudComment(
                    day = epochDayToYyyyMmDd(day),
                    tz = zoneId.id,
                    alg = algorithmVersion,
                    ord = manualOrdinal,
                    gen = localDeviceTag,
                    at = nowMs,
                )
                val comment = formatComment(localMeta)
                val resolvedExistingId = existingPlaylistId ?: findOwnedSystemPlaylistFor(
                    playlists = loadAccountPlaylists(server),
                    server = server,
                    name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
                )?.id

                val targetPlaylistId = if (resolvedExistingId != null) {
                    overwriteExistingPlaylist(server.id, resolvedExistingId, songIds, comment)
                } else {
                    val created = sourceRegistry.createPlaylist(
                        server.id,
                        PluginPlaylistCreateRequest(
                            title = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
                            isPrivate = true,
                            initialSongs = songStubs(server.id, songIds),
                        ),
                    ).getOrThrow()
                    if (created.isPublic) {
                        lockBackAndThrowPrivacy(server.id, created, "Created playlist became public.")
                    }
                    updatePrivateMetadata(server.id, created, comment)
                    created.id
                }

                // Immediate read-back to converge concurrent multi-device writers.
                val readBack = loadPrivatePlaylistDetail(server.id, targetPlaylistId)
                if (readBack.playlist.isPublic) {
                    lockBackAndThrowPrivacy(server.id, readBack.playlist, "Published playlist became public.")
                }
                val remoteMeta = parseComment(readBack.playlist.comment)
                val readBackSongs = readBack.songs.filter { it.serverId == server.id && it.id.isNotBlank() }
                if (remoteMeta != null &&
                    readBackSongs.isNotEmpty() &&
                    shouldAdoptPeerAfterWrite(localMeta, remoteMeta)
                ) {
                    val adopted = syncStore.adoptRemoteSnapshot(
                        serverId = server.id,
                        folderKey = scope.folderKey,
                        calendarDay = remoteMeta.day,
                        manualOrdinal = remoteMeta.ord,
                        algorithmVersion = remoteMeta.alg,
                        songs = readBackSongs,
                        nowMs = nowMs,
                    )
                    PublishVerifyOutcome.AdoptedPeer(
                        playlistId = targetPlaylistId,
                        snapshot = adopted,
                        peerComment = remoteMeta,
                    )
                } else {
                    PublishVerifyOutcome.Published(targetPlaylistId)
                }
            }
            if (attempt.exceptionOrNull() is PlaylistPrivacyException) {
                privacyRefused = true
            }
            attempt.getOrDefault(PublishVerifyOutcome.Skipped)
        } ?: PublishVerifyOutcome.Skipped

        if (outcome is PublishVerifyOutcome.Published || outcome is PublishVerifyOutcome.AdoptedPeer) {
            pendingStore.clearPendingPublish(server.id, day)
        } else if (persistOnFailure && !privacyRefused) {
            pendingStore.savePendingPublish(
                PendingDailyPublishRecord(
                    serverId = server.id.value,
                    folderKey = scope.folderKey,
                    day = day,
                    manualOrdinal = manualOrdinal,
                    algorithmVersion = algorithmVersion,
                    songIds = songIds,
                    generatedAtMs = nowMs,
                    zoneId = zoneId.id,
                ),
            )
        }
        return outcome
    }

    /**
     * Best-effort remote sync when the user dislikes a recommended track: removes the track from
     * `WeiloX·每日推荐` and appends it to `WeiloX·不推荐`. Never throws or blocks local state;
     * on transient network failure or timeout, persists [songId] into the offline pending queue.
     */
    suspend fun syncDislike(
        server: ServerConfig,
        songId: String,
    ) {
        if (!server.hasCloudSyncAccount() || songId.isBlank()) return
        var privacyRefused = false
        val synced = withTimeoutOrNull(DISLIKE_SYNC_TIMEOUT_MS) {
            val attempt = runSuspendCatching {
                val playlists = loadAccountPlaylists(server)
                val recoPlaylist = findOwnedSystemPlaylistFor(playlists, server, DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME)
                if (recoPlaylist != null) {
                    val recoAttempt = runSuspendCatching {
                        val detail = loadPrivatePlaylistDetail(server.id, recoPlaylist.id)
                        if (detail.playlist.isPublic) {
                            throw PlaylistPrivacyException(detail.playlist.id, "Refusing to modify a public daily recommendation playlist.")
                        }
                        val pairs = detail.songs.mapIndexedNotNull { index, song ->
                            if (song.id == songId) index to song else null
                        }
                        if (pairs.isNotEmpty()) {
                            sourceRegistry.removeSongsFromPlaylist(
                                server.id, detail.playlist, pairs.map { it.second }, pairs.map { it.first },
                            ).getOrThrow()
                            updatePrivateMetadata(server.id, detail.playlist, comment = null)
                        }
                    }
                    if (recoAttempt.exceptionOrNull() is PlaylistPrivacyException) privacyRefused = true
                }

                val dislikePlaylist = findOwnedSystemPlaylistFor(playlists, server, DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME)
                if (dislikePlaylist != null) {
                    val detail = loadPrivatePlaylistDetail(server.id, dislikePlaylist.id)
                    if (detail.playlist.isPublic) {
                        throw PlaylistPrivacyException(detail.playlist.id, "Refusing to modify a public dislike playlist.")
                    }
                    if (detail.songs.none { it.id == songId }) {
                        sourceRegistry.addSongsToPlaylist(server.id, detail.playlist, songStubs(server.id, listOf(songId))).getOrThrow()
                        updatePrivateMetadata(server.id, detail.playlist, comment = null)
                    }
                } else {
                    val created = sourceRegistry.createPlaylist(
                        server.id,
                        PluginPlaylistCreateRequest(
                            title = DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME,
                            isPrivate = true,
                            initialSongs = songStubs(server.id, listOf(songId)),
                        ),
                    ).getOrThrow()
                    if (created.isPublic) {
                        lockBackAndThrowPrivacy(server.id, created, "Created dislike playlist became public.")
                    }
                }
                true
            }
            if (attempt.exceptionOrNull() is PlaylistPrivacyException) privacyRefused = true
            attempt.getOrDefault(false)
        } ?: false

        if (synced) {
            pendingStore.removePendingDislikes(server.id, listOf(songId))
        } else if (!privacyRefused) {
            pendingStore.addPendingDislike(server.id, songId)
        }
    }

    private suspend fun overwriteExistingPlaylist(
        serverId: ServerId,
        playlistId: String,
        songIds: List<String>,
        comment: String,
    ): String {
        val caps = sourceRegistry.capabilitiesFor(serverId)
        val stub = playlistStub(serverId, playlistId, DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME)
        val incomingSongs = songStubs(serverId, songIds)
        if (caps?.supportsPlaylistTrackReplacement == true) {
            val replacedByCreate = runSuspendCatching {
                val replaced = sourceRegistry.replacePlaylistTracks(
                    serverId = serverId,
                    playlist = stub,
                    songs = incomingSongs,
                    request = PluginPlaylistReplaceRequest(
                        name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
                        isPrivate = true,
                        enforcePrivateLock = true,
                    ),
                ).getOrThrow()
                val resolvedId = replaced.playlist.id.ifBlank { playlistId }
                if (replaced.playlist.isPublic) {
                    lockBackAndThrowPrivacy(serverId, replaced.playlist.copy(id = resolvedId), "Refusing to update a public playlist.")
                }
                updatePrivateMetadata(serverId, replaced.playlist.copy(id = resolvedId), comment)
                resolvedId
            }
            replacedByCreate.getOrNull()?.let { return it }
            val err = replacedByCreate.exceptionOrNull()
            if (err is PlaylistPrivacyException) throw err
            if (err != null && err.isPrivacyRefusalMessage()) {
                throw PlaylistPrivacyException(playlistId, err.message ?: "Refusing to overwrite a public playlist.", err)
            }
        }

        // Fallback when replacePlaylistTracks is unsupported or rejected for non-privacy reasons.
        val current = loadPrivatePlaylistDetail(serverId, playlistId)
        if (current.playlist.isPublic) {
            throw PlaylistPrivacyException(playlistId, "Refusing to overwrite a public playlist.")
        }
        val removeIndexes = current.songs.indices.toList()
        if (incomingSongs.isNotEmpty()) {
            sourceRegistry.addSongsToPlaylist(serverId, current.playlist, incomingSongs).getOrThrow()
        }
        if (removeIndexes.isNotEmpty()) {
            sourceRegistry.removeSongsFromPlaylist(serverId, current.playlist, current.songs, removeIndexes).getOrThrow()
        }
        updatePrivateMetadata(serverId, current.playlist, comment)
        return playlistId
    }

    private fun Throwable.isPrivacyRefusalMessage(): Boolean {
        val msg = message?.lowercase(Locale.ROOT) ?: return false
        return msg.contains("public playlist") || msg.contains("privacy")
    }

    companion object {
        internal const val COMMENT_PREFIX = "weilox:reco:v1:"
        private const val PREFS_NAME = "weilox_daily_reco_sync"
        private const val KEY_DEVICE_TAG = "device_tag"
        private const val DEFAULT_DEVICE_TAG = "weilox-device"
        private const val SIGNAL_SYNC_TIMEOUT_MS = 3_000L
        private const val PLAYLIST_LIST_TIMEOUT_MS = 3_000L
        private const val ADOPT_TIMEOUT_MS = 4_000L
        private const val PUBLISH_TIMEOUT_MS = 5_000L
        private const val DISLIKE_SYNC_TIMEOUT_MS = 4_000L

        private val commentJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
            encodeDefaults = true
        }

        private fun SourceCapabilities.supportsCloudRecoSync(): Boolean =
            supportsUserPlaylists &&
                supportsPlaylistCreate &&
                supportsPlaylistMetadataUpdate &&
                supportsPlaylistTrackReplacement &&
                supportsPlaylistEditTracks

        /**
         * Computes a cross-device stable account scope key from the server's normalized primary URL
         * (lowercase host, no trailing slash) and username, deliberately excluding the local device
         * UUID (`server.id`).
         */
        fun computeAccountScopeKey(server: ServerConfig): String? {
            if (server.isLocalFolder || server.id.isLocalFolderId) return null
            val username = server.username.trim().lowercase(Locale.ROOT)
            if (username.isEmpty()) return null
            val rawUrl = server.primaryUrl.trim()
            if (rawUrl.isEmpty()) return null
            val normalizedUrl = runCatching {
                ServerUrlNormalizer.canonicalEndpointKey(rawUrl, allowInsecureHttp = true)
            }.getOrElse {
                rawUrl.lowercase(Locale.ROOT).trimEnd('/')
            }
            return "$normalizedUrl|$username"
        }

        fun epochDayToYyyyMmDd(epochDay: Long): Int {
            val date = LocalDate.ofEpochDay(epochDay)
            return date.year * 10_000 + date.monthValue * 100 + date.dayOfMonth
        }

        fun formatComment(comment: DailyRecommendationCloudComment): String =
            "$COMMENT_PREFIX${commentJson.encodeToString(comment)}"

        fun parseComment(raw: String?): DailyRecommendationCloudComment? {
            val text = raw?.trim().orEmpty()
            val prefixIndex = text.indexOf(COMMENT_PREFIX)
            if (prefixIndex < 0) return null
            val payload = text.substring(prefixIndex + COMMENT_PREFIX.length).trim()
            if (payload.isEmpty()) return null
            return runCatching {
                commentJson.decodeFromString(DailyRecommendationCloudComment.serializer(), payload)
            }.getOrNull()?.takeIf { parsed ->
                parsed.day >= 19_000_101 &&
                    parsed.tz.isNotBlank() &&
                    parsed.alg > 0 &&
                    parsed.ord >= 0 &&
                    parsed.gen.isNotBlank() &&
                    parsed.at > 0L
            }
        }

        /**
         * Convergence tie-breaker after publishing: higher algorithm version always wins; on equal
         * algorithm version, higher manual ordinal wins; on equal ordinal, the earlier writer (`at`
         * smaller) wins, with ties broken by `gen` lexicographical order.
         */
        fun shouldAdoptPeerAfterWrite(
            local: DailyRecommendationCloudComment,
            remote: DailyRecommendationCloudComment,
        ): Boolean {
            if (remote.day != local.day) return false
            if (remote.gen == local.gen) return false
            if (remote.alg != local.alg) return remote.alg > local.alg
            if (remote.ord != local.ord) return remote.ord > local.ord
            return remote.at < local.at || (remote.at == local.at && remote.gen < local.gen)
        }

        internal fun findOwnedSystemPlaylist(
            playlists: List<Playlist>,
            username: String,
            name: String,
        ): Playlist? {
            val expectedUser = username.trim()
            if (expectedUser.isEmpty()) return null
            return playlists.firstOrNull { playlist ->
                playlist.name == name &&
                    !playlist.isPublic &&
                    playlist.owner?.trim().equals(expectedUser, ignoreCase = true)
            }
        }

        private suspend fun loadOrCreateDeviceTag(context: Context): String = withContext(Dispatchers.IO) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existing = prefs.getString(KEY_DEVICE_TAG, null)?.trim()
            if (!existing.isNullOrEmpty()) return@withContext existing
            val generated = UUID.randomUUID().toString().replace("-", "").take(12)
            prefs.edit().putString(KEY_DEVICE_TAG, generated).apply()
            generated
        }
    }
}
