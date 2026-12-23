package com.amplayer.navidrome.ui.playlists

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.plugin.PluginTrackListPaginationState
import com.amplayer.navidrome.ui.plugin.collectBoundedPluginSongs
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

internal fun canonicalPlaylistSongKey(song: Song): String = song.id.trim()

internal fun canonicalPlaylistSongId(songId: String): String = songId.trim()

internal fun deduplicatePlaylistSongs(songs: List<Song>): List<Song> {
    if (songs.size <= 1) return songs
    val seen = LinkedHashSet<String>(songs.size)
    return buildList(songs.size) {
        for (song in songs) {
            val key = canonicalPlaylistSongKey(song)
            if (key.isNotEmpty() && seen.add(key)) add(song)
        }
    }
}

internal fun filterMissingPlaylistSongs(
    requested: List<Song>,
    existingSongIds: Set<String>,
): List<Song> {
    val existingKeys = existingSongIds.mapTo(HashSet(existingSongIds.size), ::canonicalPlaylistSongId)
    return deduplicatePlaylistSongs(requested).filter { song ->
        canonicalPlaylistSongKey(song) !in existingKeys
    }
}

internal interface PluginPlaylistMutationListener {
    fun onPluginPlaylistCreated(playlist: Playlist) {}
    fun onPluginPlaylistTracksMutated(serverId: ServerId, playlistId: String, removedSongIds: Set<String>) {}
}

internal data class PluginPlaylistCreateOutcome(
    val createdPlaylist: Playlist?,
    val addedSongIds: List<String> = emptyList(),
    val skippedSongIds: List<String> = emptyList(),
    val failedSongIds: List<String> = emptyList(),
    val unverifiedSongIds: List<String> = emptyList(),
    val failure: Throwable? = null,
) {
    val createdPlaylistId: String? get() = createdPlaylist?.id
    val isFullSuccess: Boolean get() = createdPlaylist != null && failure == null
}

internal data class PluginPlaylistTrackMutationOutcome(
    val playlistId: String,
    val addedSongIds: List<String> = emptyList(),
    val skippedSongIds: List<String> = emptyList(),
    val removedSongIds: List<String> = emptyList(),
    val failedSongIds: List<String> = emptyList(),
    val unverifiedSongIds: List<String> = emptyList(),
    val failure: Throwable? = null,
) {
    val isFullSuccess: Boolean get() = failure == null
}

private data class SequentialBatchRun(
    val succeededIds: List<String>,
    val failedIds: List<String>,
    val unverifiedIds: List<String>,
    val failure: Throwable?,
)

/**
 * Shared singleton service coordinating plugin playlist creation, track addition, track removal,
 * deduplication, sequential batching, member-ID caching, and mutation notifications for both
 * interactive UI ([PlaylistEditor]) and background automation against any registered [ServerId].
 */
@Singleton
class PluginPlaylistMutationService internal constructor(
    private val sourceRegistry: SourceRegistry?,
    private val pluginManager: PluginManager? = null,
) {
    @Inject
    constructor(
        optionalSourceRegistry: Optional<SourceRegistry>,
        optionalPluginManager: Optional<PluginManager>,
    ) : this(
        sourceRegistry = optionalSourceRegistry.orElse(null),
        pluginManager = optionalPluginManager.orElse(null),
    )

    private val membersCache = ConcurrentHashMap<Pair<ServerId, String>, MutableSet<String>>()
    private val listeners = CopyOnWriteArrayList<PluginPlaylistMutationListener>()

    internal fun registerListener(listener: PluginPlaylistMutationListener): () -> Unit {
        listeners.addIfAbsent(listener)
        return { listeners.remove(listener) }
    }

    internal fun resolveMaxPlaylistBatchSize(serverId: ServerId): Int {
        val pluginId = serverId.pluginIdOrNull ?: return PluginRequestPolicy.DEFAULT_MAX_PLAYLIST_BATCH_SIZE
        val policy = pluginManager?.installedPlugins?.value
            ?.firstOrNull { it.pluginId == pluginId }
            ?.requestPolicy
        return policy?.effectiveMaxPlaylistBatchSize ?: PluginRequestPolicy.DEFAULT_MAX_PLAYLIST_BATCH_SIZE
    }

    internal fun clearMemberCache(serverId: ServerId? = null) {
        if (serverId == null) membersCache.clear() else membersCache.keys.removeIf { it.first == serverId }
    }

    internal fun readCachedMemberIds(
        serverId: ServerId,
        playlistId: String,
        fallbackSnapshot: (() -> Pair<List<Song>, Boolean>?)? = null,
    ): Set<String>? {
        val cacheKey = serverId to playlistId
        membersCache[cacheKey]?.let { set -> synchronized(set) { return set.toSet() } }
        val snapshot = fallbackSnapshot?.invoke()
        if (snapshot != null && snapshot.second) {
            val memberIds = snapshot.first.mapTo(LinkedHashSet(snapshot.first.size), ::canonicalPlaylistSongKey)
            membersCache[cacheKey] = memberIds
            return memberIds.toSet()
        }
        return null
    }

    internal suspend fun fetchAndCacheMemberIds(serverId: ServerId, playlist: Playlist): Set<String>? {
        val registry = sourceRegistry ?: return null
        return runSuspendCatching { fetchAndCacheMemberIdsOrThrow(registry, serverId, playlist) }.getOrNull()
    }

    internal fun recordMembersAdded(serverId: ServerId, playlistId: String, songs: List<Song>) {
        val existing = membersCache[serverId to playlistId] ?: return
        synchronized(existing) { songs.forEach { existing.add(canonicalPlaylistSongKey(it)) } }
    }

    internal fun recordMembersRemoved(serverId: ServerId, playlistId: String, songIds: Collection<String>) {
        val existing = membersCache[serverId to playlistId] ?: return
        synchronized(existing) { songIds.forEach { existing.remove(canonicalPlaylistSongId(it)) } }
    }

    internal suspend fun createPlaylistWithSongs(
        serverId: ServerId,
        title: String,
        songs: List<Song> = emptyList(),
        existingCreatedPlaylist: Playlist? = null,
        description: String? = null,
        isPrivate: Boolean = false,
        onPlaylistCreated: ((Playlist) -> Unit)? = null,
        onTracksMutated: ((ServerId, String, Set<String>) -> Unit)? = null,
    ): PluginPlaylistCreateOutcome {
        val registry = sourceRegistry
            ?: return PluginPlaylistCreateOutcome(
                createdPlaylist = existingCreatedPlaylist,
                failedSongIds = deduplicatePlaylistSongs(songs).map(::canonicalPlaylistSongKey),
                failure = IllegalStateException("Plugin runtime unavailable"),
            )
        val (uniqueSongs, duplicateSkippedIds) = partitionUniqueAndDuplicateSongs(songs)

        val created = if (existingCreatedPlaylist != null) {
            existingCreatedPlaylist
        } else {
            val createResult = runSuspendCatching {
                registry.createPlaylist(
                    serverId,
                    PluginPlaylistCreateRequest(title = title, description = description, isPrivate = isPrivate),
                ).getOrThrow()
            }
            createResult.getOrElse { err ->
                val allIds = uniqueSongs.map(::canonicalPlaylistSongKey)
                val ambiguous = isAmbiguousMutationError(err)
                return PluginPlaylistCreateOutcome(
                    createdPlaylist = null,
                    skippedSongIds = duplicateSkippedIds,
                    failedSongIds = if (ambiguous) emptyList() else allIds,
                    unverifiedSongIds = if (ambiguous) allIds else emptyList(),
                    failure = err,
                )
            }.also { newlyCreated ->
                membersCache[serverId to newlyCreated.id] = LinkedHashSet()
                onPlaylistCreated?.invoke(newlyCreated)
                listeners.forEach { it.onPluginPlaylistCreated(newlyCreated) }
            }
        }

        if (uniqueSongs.isEmpty()) {
            return PluginPlaylistCreateOutcome(createdPlaylist = created, skippedSongIds = duplicateSkippedIds)
        }

        // Preserve createdPlaylistId and exact per-song accounting if any sequential batch fails.
        val batchOutcome = executeSequentialAddBatches(
            registry = registry,
            serverId = serverId,
            playlist = created,
            songsToAdd = uniqueSongs,
            skippedSongIds = duplicateSkippedIds,
            onTracksMutated = onTracksMutated,
        )
        return PluginPlaylistCreateOutcome(
            createdPlaylist = created,
            addedSongIds = batchOutcome.addedSongIds,
            skippedSongIds = batchOutcome.skippedSongIds,
            failedSongIds = batchOutcome.failedSongIds,
            unverifiedSongIds = batchOutcome.unverifiedSongIds,
            failure = batchOutcome.failure,
        )
    }

    internal suspend fun addSongsToPlaylist(
        serverId: ServerId,
        playlist: Playlist,
        songs: List<Song>,
        existingMemberIdsOverride: Set<String>? = null,
        fallbackSnapshot: (() -> Pair<List<Song>, Boolean>?)? = null,
        failOnLookupError: Boolean = false,
        onTracksMutated: ((ServerId, String, Set<String>) -> Unit)? = null,
    ): PluginPlaylistTrackMutationOutcome {
        val registry = sourceRegistry
            ?: return PluginPlaylistTrackMutationOutcome(
                playlistId = playlist.id,
                failedSongIds = deduplicatePlaylistSongs(songs).map(::canonicalPlaylistSongKey),
                failure = IllegalStateException("Plugin runtime unavailable"),
            )
        val (uniqueRequested, duplicateSkippedIds) = partitionUniqueAndDuplicateSongs(songs)
        if (uniqueRequested.isEmpty()) {
            return PluginPlaylistTrackMutationOutcome(playlistId = playlist.id, skippedSongIds = duplicateSkippedIds)
        }

        val existingMemberIds = resolveExistingMembers(
            registry = registry,
            serverId = serverId,
            playlist = playlist,
            existingMemberIdsOverride = existingMemberIdsOverride,
            fallbackSnapshot = fallbackSnapshot,
            failOnLookupError = failOnLookupError,
        ).getOrElse { err ->
            return PluginPlaylistTrackMutationOutcome(
                playlistId = playlist.id,
                skippedSongIds = duplicateSkippedIds,
                failedSongIds = uniqueRequested.map(::canonicalPlaylistSongKey),
                failure = err,
            )
        }

        val missing = filterMissingPlaylistSongs(uniqueRequested, existingMemberIds)
        val missingKeySet = missing.mapTo(HashSet(missing.size), ::canonicalPlaylistSongKey)
        val alreadyPresentSkippedIds = uniqueRequested.map(::canonicalPlaylistSongKey).filter { it !in missingKeySet }
        val allSkippedIds = duplicateSkippedIds + alreadyPresentSkippedIds
        if (missing.isEmpty()) {
            return PluginPlaylistTrackMutationOutcome(playlistId = playlist.id, skippedSongIds = allSkippedIds)
        }
        return executeSequentialAddBatches(registry, serverId, playlist, missing, allSkippedIds, onTracksMutated)
    }

    internal suspend fun removeSongsFromPlaylist(
        serverId: ServerId,
        playlist: Playlist,
        songs: List<Song>,
        onTracksRemoved: ((ServerId, String, Set<String>) -> Unit)? = null,
    ): PluginPlaylistTrackMutationOutcome {
        val registry = sourceRegistry
            ?: return PluginPlaylistTrackMutationOutcome(
                playlistId = playlist.id,
                failedSongIds = deduplicatePlaylistSongs(songs).map(::canonicalPlaylistSongKey),
                failure = IllegalStateException("Plugin runtime unavailable"),
            )
        val uniqueTarget = deduplicatePlaylistSongs(songs)
        if (uniqueTarget.isEmpty()) return PluginPlaylistTrackMutationOutcome(playlistId = playlist.id)

        val run = runSequentialBatches(
            serverId = serverId,
            songs = uniqueTarget,
            executeBatch = { batch -> registry.removeSongsFromPlaylist(serverId, playlist, batch).getOrThrow() },
            onBatchSuccess = { _, keys -> recordMembersRemoved(serverId, playlist.id, keys) },
        )
        if (run.succeededIds.isNotEmpty()) {
            val removedSet = run.succeededIds.toCollection(LinkedHashSet(run.succeededIds.size))
            onTracksRemoved?.invoke(serverId, playlist.id, removedSet)
            listeners.forEach { it.onPluginPlaylistTracksMutated(serverId, playlist.id, removedSet) }
        }
        return PluginPlaylistTrackMutationOutcome(
            playlistId = playlist.id,
            removedSongIds = run.succeededIds,
            failedSongIds = run.failedIds,
            unverifiedSongIds = run.unverifiedIds,
            failure = run.failure,
        )
    }

    private suspend fun executeSequentialAddBatches(
        registry: SourceRegistry,
        serverId: ServerId,
        playlist: Playlist,
        songsToAdd: List<Song>,
        skippedSongIds: List<String>,
        onTracksMutated: ((ServerId, String, Set<String>) -> Unit)?,
    ): PluginPlaylistTrackMutationOutcome {
        val run = runSequentialBatches(
            serverId = serverId,
            songs = songsToAdd,
            executeBatch = { batch -> registry.addSongsToPlaylist(serverId, playlist, batch).getOrThrow() },
            onBatchSuccess = { batch, _ -> recordMembersAdded(serverId, playlist.id, batch) },
        )
        if (run.succeededIds.isNotEmpty()) {
            onTracksMutated?.invoke(serverId, playlist.id, emptySet())
            listeners.forEach { it.onPluginPlaylistTracksMutated(serverId, playlist.id, emptySet()) }
        }
        return PluginPlaylistTrackMutationOutcome(
            playlistId = playlist.id,
            addedSongIds = run.succeededIds,
            skippedSongIds = skippedSongIds,
            failedSongIds = run.failedIds,
            unverifiedSongIds = run.unverifiedIds,
            failure = run.failure,
        )
    }

    private suspend fun runSequentialBatches(
        serverId: ServerId,
        songs: List<Song>,
        executeBatch: suspend (List<Song>) -> Unit,
        onBatchSuccess: (List<Song>, List<String>) -> Unit,
    ): SequentialBatchRun {
        val batches = songs.chunked(resolveMaxPlaylistBatchSize(serverId))
        val succeededIds = ArrayList<String>(songs.size)
        val failedIds = ArrayList<String>()
        val unverifiedIds = ArrayList<String>()
        var batchFailure: Throwable? = null

        for (batchIndex in batches.indices) {
            val batch = batches[batchIndex]
            val batchKeys = batch.map(::canonicalPlaylistSongKey)
            val result = runSuspendCatching { executeBatch(batch) }
            if (result.isSuccess) {
                succeededIds.addAll(batchKeys)
                onBatchSuccess(batch, batchKeys)
            } else {
                val err = result.exceptionOrNull() ?: IllegalStateException("Playlist batch mutation failed")
                batchFailure = err
                if (isAmbiguousMutationError(err)) unverifiedIds.addAll(batchKeys) else failedIds.addAll(batchKeys)
                for (remIndex in (batchIndex + 1) until batches.size) {
                    failedIds.addAll(batches[remIndex].map(::canonicalPlaylistSongKey))
                }
                break
            }
        }
        return SequentialBatchRun(succeededIds, failedIds, unverifiedIds, batchFailure)
    }

    private suspend fun resolveExistingMembers(
        registry: SourceRegistry,
        serverId: ServerId,
        playlist: Playlist,
        existingMemberIdsOverride: Set<String>?,
        fallbackSnapshot: (() -> Pair<List<Song>, Boolean>?)?,
        failOnLookupError: Boolean,
    ): Result<Set<String>> {
        if (existingMemberIdsOverride != null) return Result.success(existingMemberIdsOverride)
        readCachedMemberIds(serverId, playlist.id, fallbackSnapshot)?.let { return Result.success(it) }
        if (failOnLookupError) {
            return runSuspendCatching { fetchAndCacheMemberIdsOrThrow(registry, serverId, playlist) }
        }
        val fallback = fetchAndCacheMemberIds(serverId, playlist)
            ?: fallbackSnapshot?.invoke()?.first?.mapTo(HashSet(), ::canonicalPlaylistSongKey)
            ?: emptySet()
        return Result.success(fallback)
    }

    private suspend fun fetchAndCacheMemberIdsOrThrow(
        registry: SourceRegistry,
        serverId: ServerId,
        playlist: Playlist,
    ): Set<String> {
        val firstPage = registry.getPlaylistDetail(serverId, playlist, page = 1).getOrThrow()
        val expanded = collectBoundedPluginSongs(
            initialSongs = firstPage.songs,
            initialPagination = PluginTrackListPaginationState.fromInitialPlaylistDetail(firstPage),
            fetchPage = { page -> registry.getPlaylistSongs(serverId, firstPage.playlist, page = page) },
        )
        val memberIds = expanded.songs.mapTo(LinkedHashSet(expanded.songs.size), ::canonicalPlaylistSongKey)
        if (expanded.pagination.songsIsEnd) membersCache[serverId to playlist.id] = memberIds
        return memberIds.toSet()
    }

    private fun partitionUniqueAndDuplicateSongs(songs: List<Song>): Pair<List<Song>, List<String>> {
        if (songs.isEmpty()) return emptyList<Song>() to emptyList()
        val seen = LinkedHashSet<String>(songs.size)
        val unique = ArrayList<Song>(songs.size)
        val duplicates = ArrayList<String>()
        for (song in songs) {
            val key = canonicalPlaylistSongKey(song)
            if (key.isEmpty()) continue
            if (seen.add(key)) unique.add(song) else duplicates.add(key)
        }
        return unique to duplicates
    }

    private fun isAmbiguousMutationError(err: Throwable): Boolean {
        var cur: Throwable? = err
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is PluginSourceException) return cur.code == PluginErrorCode.TIMEOUT
            if (cur is SocketTimeoutException || cur is IOException) return true
            cur = cur.cause
            depth++
        }
        return false
    }
}
