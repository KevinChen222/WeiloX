package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Persists confirmed plugin account mutations to [PluginSnapshotStorageController] with per-slice
 * cancellation, monotonic write tokens, and session/auth-revision guards so stale or superseded
 * writes cannot pollute another server or account scope.
 */
internal class PluginMutationSnapshotWriter(
    private val scope: CoroutineScope,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val snapshotStorage: PluginSnapshotStorageController?,
    private val readState: () -> PluginLibraryState,
    private val updateState: ((PluginLibraryState) -> PluginLibraryState) -> Unit,
    private val clockMs: () -> Long,
    private val currentAuthRevision: (() -> Long?)? = null,
) {
    private enum class MutationSlice {
        LIKED_SONGS,
        SAVED_ALBUMS,
        FOLLOWED_ARTISTS,
        PLAYLISTS,
        SUBSCRIBED_PODCASTS,
    }

    private data class WriteGuard(
        val storage: PluginSnapshotStorageController,
        val epoch: Long,
        val expectedAuthRevision: Long,
    )

    private val activeJobs = ConcurrentHashMap<MutationSlice, Job>()
    private val requestTokens = ConcurrentHashMap<MutationSlice, AtomicLong>()

    fun persistLikedSongsMutation(serverId: ServerId, song: Song, liked: Boolean) {
        val guard = beginWrite(serverId) ?: return
        val nowMs = clockMs()
        var inMemorySnapshot: PluginCatalogPage<Song>? = null
        updateState { cur ->
            if (cur.serverId == serverId &&
                cur.authRevision == guard.expectedAuthRevision &&
                cur.likedSongsPage > 0
            ) {
                inMemorySnapshot = PluginCatalogPage(
                    items = cur.likedSongs,
                    page = cur.likedSongsPage,
                    isEnd = cur.likedSongsEnd,
                )
                cur.copy(likedSongsSavedAtMs = nowMs)
            } else {
                inMemorySnapshot = null
                cur
            }
        }
        launchWrite(
            serverId = serverId,
            slice = MutationSlice.LIKED_SONGS,
            guard = guard,
            inMemorySnapshot = inMemorySnapshot,
            loadFallback = {
                val existing = guard.storage.loadUserLikedSongsSnapshot(serverId)?.data
                val starredSong = song.copy(isStarred = true)
                if (existing != null) {
                    val nextItems = if (liked) {
                        (listOf(starredSong) + existing.items.filterNot { it.id == song.id }).toImmutableList()
                    } else {
                        existing.items.filterNot { it.id == song.id }.toImmutableList()
                    }
                    existing.copy(items = nextItems)
                } else if (liked) {
                    PluginCatalogPage(items = persistentListOf(starredSong), page = 1, isEnd = false)
                } else {
                    null
                }
            },
            saveSnapshot = { page -> guard.storage.saveUserLikedSongsSnapshot(serverId, page) },
        )
    }

    fun persistSavedAlbumsMutation(serverId: ServerId, album: Album, saved: Boolean) {
        val guard = beginWrite(serverId) ?: return
        val nowMs = clockMs()
        var inMemorySnapshot: PluginCatalogPage<Album>? = null
        updateState { cur ->
            if (cur.serverId == serverId &&
                cur.authRevision == guard.expectedAuthRevision &&
                cur.albumsPage > 0
            ) {
                inMemorySnapshot = PluginCatalogPage(
                    items = cur.savedAlbums,
                    page = cur.albumsPage,
                    isEnd = cur.albumsEnd,
                )
                cur.copy(savedAlbumsSavedAtMs = nowMs)
            } else {
                inMemorySnapshot = null
                cur
            }
        }
        launchWrite(
            serverId = serverId,
            slice = MutationSlice.SAVED_ALBUMS,
            guard = guard,
            inMemorySnapshot = inMemorySnapshot,
            loadFallback = {
                val existing = guard.storage.loadUserSavedAlbumsSnapshot(serverId)?.data
                val starredAlbum = album.copy(isStarred = true)
                if (existing != null) {
                    val nextItems = if (saved) {
                        (listOf(starredAlbum) + existing.items.filterNot { it.id == album.id }).toImmutableList()
                    } else {
                        existing.items.filterNot { it.id == album.id }.toImmutableList()
                    }
                    existing.copy(items = nextItems)
                } else if (saved) {
                    PluginCatalogPage(items = persistentListOf(starredAlbum), page = 1, isEnd = false)
                } else {
                    null
                }
            },
            saveSnapshot = { page -> guard.storage.saveUserSavedAlbumsSnapshot(serverId, page) },
        )
    }

    fun persistFollowedArtistsMutation(serverId: ServerId, artist: Artist, followed: Boolean) {
        val guard = beginWrite(serverId) ?: return
        val nowMs = clockMs()
        var inMemorySnapshot: PluginCatalogPage<Artist>? = null
        updateState { cur ->
            if (cur.serverId == serverId &&
                cur.authRevision == guard.expectedAuthRevision &&
                cur.artistsPage > 0
            ) {
                inMemorySnapshot = PluginCatalogPage(
                    items = cur.followedArtists,
                    page = cur.artistsPage,
                    isEnd = cur.artistsEnd,
                )
                cur.copy(followedArtistsSavedAtMs = nowMs)
            } else {
                inMemorySnapshot = null
                cur
            }
        }
        launchWrite(
            serverId = serverId,
            slice = MutationSlice.FOLLOWED_ARTISTS,
            guard = guard,
            inMemorySnapshot = inMemorySnapshot,
            loadFallback = {
                val existing = guard.storage.loadUserFollowedArtistsSnapshot(serverId)?.data
                val starredArtist = artist.copy(isStarred = true)
                if (existing != null) {
                    val nextItems = if (followed) {
                        (listOf(starredArtist) + existing.items.filterNot { it.id == artist.id }).toImmutableList()
                    } else {
                        existing.items.filterNot { it.id == artist.id }.toImmutableList()
                    }
                    existing.copy(items = nextItems)
                } else if (followed) {
                    PluginCatalogPage(items = persistentListOf(starredArtist), page = 1, isEnd = false)
                } else {
                    null
                }
            },
            saveSnapshot = { page -> guard.storage.saveUserFollowedArtistsSnapshot(serverId, page) },
        )
    }

    fun persistPlaylistsMutation(
        serverId: ServerId,
        fallbackTransform: (PluginUserPlaylistsPage) -> PluginUserPlaylistsPage,
    ) {
        val guard = beginWrite(serverId) ?: return
        val nowMs = clockMs()
        var inMemorySnapshot: PluginUserPlaylistsPage? = null
        updateState { cur ->
            if (cur.serverId == serverId &&
                cur.authRevision == guard.expectedAuthRevision &&
                cur.playlistsPage > 0
            ) {
                inMemorySnapshot = PluginUserPlaylistsPage(
                    likedPlaylist = cur.likedPlaylist,
                    created = cur.createdPlaylists,
                    subscribed = cur.subscribedPlaylists,
                    page = cur.playlistsPage,
                    isEnd = cur.playlistsEnd,
                )
                cur.copy(playlistsSavedAtMs = nowMs)
            } else {
                inMemorySnapshot = null
                cur
            }
        }
        launchWrite(
            serverId = serverId,
            slice = MutationSlice.PLAYLISTS,
            guard = guard,
            inMemorySnapshot = inMemorySnapshot,
            loadFallback = {
                val existing = guard.storage.loadUserPlaylistsSnapshot(serverId)?.data
                    ?: PluginUserPlaylistsPage(page = 1, isEnd = false)
                fallbackTransform(existing)
            },
            saveSnapshot = { page -> guard.storage.saveUserPlaylistsSnapshot(serverId, page) },
        )
    }

    fun persistSubscribedPodcastsMutation(serverId: ServerId, podcast: Podcast, subscribed: Boolean) {
        val guard = beginWrite(serverId) ?: return
        val nowMs = clockMs()
        val normalized = podcast.copy(serverId = podcast.serverId ?: serverId, subscribed = subscribed)
        var inMemorySnapshot: PluginCatalogPage<Podcast>? = null
        updateState { cur ->
            if (cur.serverId == serverId &&
                cur.authRevision == guard.expectedAuthRevision &&
                cur.subscribedPodcastsPage > 0
            ) {
                inMemorySnapshot = PluginCatalogPage(
                    items = cur.subscribedPodcasts,
                    page = cur.subscribedPodcastsPage,
                    isEnd = cur.subscribedPodcastsEnd,
                )
                cur.copy(subscribedPodcastsSavedAtMs = nowMs)
            } else {
                inMemorySnapshot = null
                cur
            }
        }
        launchWrite(
            serverId = serverId,
            slice = MutationSlice.SUBSCRIBED_PODCASTS,
            guard = guard,
            inMemorySnapshot = inMemorySnapshot,
            loadFallback = {
                val existing = guard.storage.loadUserSubscribedPodcastsSnapshot(serverId)?.data
                if (existing != null) {
                    val nextItems = if (subscribed) {
                        (listOf(normalized) + existing.items.filterNot { it.id == normalized.id }).toImmutableList()
                    } else {
                        existing.items.filterNot { it.id == normalized.id }.toImmutableList()
                    }
                    existing.copy(items = nextItems)
                } else if (subscribed) {
                    PluginCatalogPage(items = persistentListOf(normalized), page = 1, isEnd = false)
                } else {
                    null
                }
            },
            saveSnapshot = { page -> guard.storage.saveUserSubscribedPodcastsSnapshot(serverId, page) },
        )
    }

    fun cancelAll() {
        // Bump every slice token before cancelling so in-flight or queued writes treat themselves as stale.
        requestTokens.values.forEach { it.incrementAndGet() }
        val snapshot = activeJobs.values.toList()
        activeJobs.clear()
        snapshot.forEach { it.cancel() }
    }

    private fun beginWrite(serverId: ServerId): WriteGuard? {
        val storage = snapshotStorage ?: return null
        val currentState = readState()
        if (currentState.serverId != serverId) return null
        val epoch = sessionCoordinator.currentEpoch()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return null
        val expectedAuthRevision = currentState.authRevision
        if (currentAuthRevision?.invoke()?.let { it != expectedAuthRevision } == true) return null
        return WriteGuard(
            storage = storage,
            epoch = epoch,
            expectedAuthRevision = expectedAuthRevision,
        )
    }

    private fun nextToken(slice: MutationSlice): Long =
        requestTokens.computeIfAbsent(slice) { AtomicLong(0L) }.incrementAndGet()

    private fun isCurrentToken(slice: MutationSlice, token: Long): Boolean =
        requestTokens[slice]?.get() == token

    private fun isWriteCurrent(
        serverId: ServerId,
        guard: WriteGuard,
        slice: MutationSlice,
        token: Long,
    ): Boolean {
        if (!sessionCoordinator.isSessionCurrent(guard.epoch, serverId)) return false
        if (!isCurrentToken(slice, token)) return false
        val currentState = readState()
        if (currentState.serverId != serverId || currentState.authRevision != guard.expectedAuthRevision) return false
        if (currentAuthRevision?.invoke()?.let { it != guard.expectedAuthRevision } == true) return false
        return true
    }

    private fun <T> launchWrite(
        serverId: ServerId,
        slice: MutationSlice,
        guard: WriteGuard,
        inMemorySnapshot: T?,
        loadFallback: suspend () -> T?,
        saveSnapshot: suspend (T) -> Unit,
    ) {
        // Supersede any older queued or in-flight write for the same slice before cancelling it.
        val token = nextToken(slice)
        activeJobs[slice]?.cancel()
        val job = scope.launch {
            runSuspendCatching {
                if (!isWriteCurrent(serverId, guard, slice, token)) return@runSuspendCatching
                val pageToSave = inMemorySnapshot ?: loadFallback()
                if (pageToSave != null && isWriteCurrent(serverId, guard, slice, token)) {
                    saveSnapshot(pageToSave)
                }
            }
        }
        if (isCurrentToken(slice, token)) {
            activeJobs[slice] = job
        } else {
            job.cancel()
        }
        job.invokeOnCompletion {
            activeJobs.remove(slice, job)
        }
    }
}
