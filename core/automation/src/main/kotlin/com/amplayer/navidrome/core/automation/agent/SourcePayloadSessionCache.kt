package com.amplayer.navidrome.core.automation.agent

import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import javax.inject.Inject
import javax.inject.Singleton

sealed interface TrackCacheLookupResult {
    data class Found(val track: AgentResolvedTrack) : TrackCacheLookupResult
    data class SourceMismatch(
        val songId: String,
        val expectedServerId: String,
        val expectedAccountRef: String,
        val actualServerId: String,
        val actualAccountRef: String,
    ) : TrackCacheLookupResult
    data class Unknown(val songId: String) : TrackCacheLookupResult
}

sealed interface BatchTrackLookupResult {
    data class Resolved(val tracks: List<AgentResolvedTrack>) : BatchTrackLookupResult
    data class Failed(val errorCode: String, val message: String) : BatchTrackLookupResult
}

sealed interface PlaylistCacheLookupResult {
    data class Found(val playlist: AgentPlaylistSummary) : PlaylistCacheLookupResult
    data class SourceMismatch(
        val playlistId: String,
        val expectedServerId: String,
        val expectedAccountRef: String,
        val actualServerId: String,
        val actualAccountRef: String,
    ) : PlaylistCacheLookupResult
    data class Unknown(val playlistId: String) : PlaylistCacheLookupResult
}

/**
 * Bounded in-memory cache keeping plugin `sourcePayloadJson` strictly inside host memory keyed by
 * `(serverId, accountRef)` so agent callers operate on opaque IDs only.
 *
 * Clears on session revocation, account switch, or logout, and rejects unknown or cross-scope IDs.
 */
@Singleton
class SourcePayloadSessionCache private constructor(
    private val maxScopes: Int,
    private val maxTracksPerScope: Int,
    private val maxPlaylistsPerScope: Int,
) {
    @Inject
    constructor(sessionManager: AdbAutomationSessionManager) : this(
        maxScopes = DEFAULT_MAX_SCOPES,
        maxTracksPerScope = DEFAULT_MAX_TRACKS_PER_SCOPE,
        maxPlaylistsPerScope = DEFAULT_MAX_PLAYLISTS_PER_SCOPE,
    ) {
        sessionManager.addRevocationListener { clearAll() }
    }

    private data class ScopeKey(val serverId: String, val accountRef: String)

    private class ScopeBucket(
        private val maxTracks: Int,
        private val maxPlaylists: Int,
    ) {
        val tracks = LinkedHashMap<String, AgentResolvedTrack>(32, 0.75f, true)
        val playlists = LinkedHashMap<String, AgentPlaylistSummary>(16, 0.75f, true)

        fun putTrack(track: AgentResolvedTrack) {
            tracks[track.songId] = track
            trimToLimit(tracks, maxTracks)
        }

        fun putPlaylist(playlist: AgentPlaylistSummary) {
            playlists[playlist.playlistId] = playlist
            trimToLimit(playlists, maxPlaylists)
        }

        private fun <K, V> trimToLimit(map: LinkedHashMap<K, V>, limit: Int) {
            val iterator = map.entries.iterator()
            while (map.size > limit && iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
    }

    private val lock = Any()
    private val buckets = LinkedHashMap<ScopeKey, ScopeBucket>(8, 0.75f, true)

    fun putTracks(serverId: String, accountRef: String, tracks: List<AgentResolvedTrack>) {
        val server = serverId.trim()
        val account = accountRef.trim()
        if (server.isEmpty() || account.isEmpty() || tracks.isEmpty()) return
        synchronized(lock) {
            val bucket = getOrCreateBucketLocked(ScopeKey(server, account))
            for (track in tracks) {
                val songId = track.songId.trim()
                if (songId.isEmpty()) continue
                // Reject mismatched track metadata rather than silently indexing under another scope.
                if (track.serverId.trim() != server || track.accountRef.trim() != account) continue
                bucket.putTrack(track.copy(songId = songId, serverId = server, accountRef = account))
            }
        }
    }

    fun putPlaylists(serverId: String, accountRef: String, playlists: List<AgentPlaylistSummary>) {
        val server = serverId.trim()
        val account = accountRef.trim()
        if (server.isEmpty() || account.isEmpty() || playlists.isEmpty()) return
        synchronized(lock) {
            val bucket = getOrCreateBucketLocked(ScopeKey(server, account))
            for (playlist in playlists) {
                val playlistId = playlist.playlistId.trim()
                if (playlistId.isEmpty()) continue
                if (playlist.serverId.trim() != server || playlist.accountRef.trim() != account) continue
                bucket.putPlaylist(playlist.copy(playlistId = playlistId, serverId = server, accountRef = account))
            }
        }
    }

    fun resolveTrack(serverId: String, accountRef: String, songId: String): TrackCacheLookupResult {
        val server = serverId.trim()
        val account = accountRef.trim()
        val normalizedId = songId.trim()
        if (normalizedId.isEmpty()) return TrackCacheLookupResult.Unknown(songId)
        val expected = ScopeKey(server, account)
        return synchronized(lock) {
            buckets[expected]?.tracks?.get(normalizedId)?.let { return@synchronized TrackCacheLookupResult.Found(it) }
            for ((otherKey, bucket) in buckets) {
                if (otherKey != expected && normalizedId in bucket.tracks) {
                    return@synchronized TrackCacheLookupResult.SourceMismatch(
                        normalizedId, server, account, otherKey.serverId, otherKey.accountRef,
                    )
                }
            }
            TrackCacheLookupResult.Unknown(normalizedId)
        }
    }

    fun resolveTracks(serverId: String, accountRef: String, songIds: List<String>): BatchTrackLookupResult {
        if (songIds.isEmpty()) return BatchTrackLookupResult.Resolved(emptyList())
        val resolved = ArrayList<AgentResolvedTrack>(songIds.size)
        for (rawId in songIds) {
            when (val lookup = resolveTrack(serverId, accountRef, rawId)) {
                is TrackCacheLookupResult.Found -> resolved += lookup.track
                is TrackCacheLookupResult.SourceMismatch -> return BatchTrackLookupResult.Failed(
                    AgentToolErrorCodes.SOURCE_MISMATCH,
                    "Track '${lookup.songId}' belongs to a different source or account",
                )
                is TrackCacheLookupResult.Unknown -> return BatchTrackLookupResult.Failed(
                    AgentToolErrorCodes.UNKNOWN_TRACK_REF,
                    "Track '${lookup.songId}' is unknown in the current session cache; search first",
                )
            }
        }
        return BatchTrackLookupResult.Resolved(resolved)
    }

    fun resolvePlaylist(serverId: String, accountRef: String, playlistId: String): PlaylistCacheLookupResult {
        val server = serverId.trim()
        val account = accountRef.trim()
        val normalizedId = playlistId.trim()
        if (normalizedId.isEmpty()) return PlaylistCacheLookupResult.Unknown(playlistId)
        val expected = ScopeKey(server, account)
        return synchronized(lock) {
            buckets[expected]?.playlists?.get(normalizedId)?.let { return@synchronized PlaylistCacheLookupResult.Found(it) }
            for ((otherKey, bucket) in buckets) {
                if (otherKey != expected && normalizedId in bucket.playlists) {
                    return@synchronized PlaylistCacheLookupResult.SourceMismatch(
                        normalizedId, server, account, otherKey.serverId, otherKey.accountRef,
                    )
                }
            }
            PlaylistCacheLookupResult.Unknown(normalizedId)
        }
    }

    fun findPlaylistsByName(serverId: String, accountRef: String, name: String): List<AgentPlaylistSummary> {
        val targetName = name.trim()
        if (targetName.isEmpty()) return emptyList()
        val key = ScopeKey(serverId.trim(), accountRef.trim())
        return synchronized(lock) {
            buckets[key]?.playlists?.values?.filter { it.name.trim() == targetName }?.toList().orEmpty()
        }
    }

    fun onAccountChanged(serverId: String, newAccountRef: String?): Int {
        val normalizedServer = serverId.trim()
        if (normalizedServer.isEmpty()) return 0
        val normalizedNewRef = newAccountRef?.trim()?.takeIf { it.isNotEmpty() }
        return synchronized(lock) {
            val keysToRemove = buckets.keys.filter { it.serverId == normalizedServer && it.accountRef != normalizedNewRef }
            keysToRemove.forEach { buckets.remove(it) }
            keysToRemove.size
        }
    }

    fun onLogout(serverId: String): Int = onAccountChanged(serverId, newAccountRef = null)

    fun clearAll() {
        synchronized(lock) { buckets.clear() }
    }

    fun cachedTrackCount(serverId: String, accountRef: String): Int = synchronized(lock) {
        buckets[ScopeKey(serverId.trim(), accountRef.trim())]?.tracks?.size ?: 0
    }

    fun cachedPlaylistCount(serverId: String, accountRef: String): Int = synchronized(lock) {
        buckets[ScopeKey(serverId.trim(), accountRef.trim())]?.playlists?.size ?: 0
    }

    private fun getOrCreateBucketLocked(key: ScopeKey): ScopeBucket {
        buckets[key]?.let { return it }
        val bucket = ScopeBucket(maxTracks = maxTracksPerScope, maxPlaylists = maxPlaylistsPerScope)
        buckets[key] = bucket
        val iterator = buckets.entries.iterator()
        while (buckets.size > maxScopes && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
        return bucket
    }

    companion object {
        const val DEFAULT_MAX_SCOPES: Int = 16
        const val DEFAULT_MAX_TRACKS_PER_SCOPE: Int = 500
        const val DEFAULT_MAX_PLAYLISTS_PER_SCOPE: Int = 200

        fun createForTesting(
            sessionManager: AdbAutomationSessionManager? = null,
            maxScopes: Int = DEFAULT_MAX_SCOPES,
            maxTracksPerScope: Int = DEFAULT_MAX_TRACKS_PER_SCOPE,
            maxPlaylistsPerScope: Int = DEFAULT_MAX_PLAYLISTS_PER_SCOPE,
        ): SourcePayloadSessionCache {
            val cache = SourcePayloadSessionCache(maxScopes, maxTracksPerScope, maxPlaylistsPerScope)
            sessionManager?.addRevocationListener { cache.clearAll() }
            return cache
        }
    }
}
