package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.source.PluginPlaybackContinuationContext
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.plugin.PLUGIN_PLAYBACK_MAX_TRACKS
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Resolves optional continuation tracks after single-song playback via Hybrid precedence:
 * 1. Primary: plugin `getPlaybackContinuation(musicItem, context?)` hook when exported.
 * 2. Fallback: when `getPlaybackContinuation` is not exported and `song.expandAlbumOnSinglePlay`
 *    with non-blank `albumId`, fetches page-1 album tracks via `getAlbumDetail` and slices tracks
 *    strictly after `song.id`.
 *
 * Appends resolved tracks into `QueueSection.CONTINUATION` guarded by session/auth, monotonic
 * generation, and `expectedCurrentQueueItemId`.
 */
internal class PluginContinuationPlaybackExpander(
    private val scope: CoroutineScope,
    private val playbackController: PlaybackController,
    private val sourceRegistry: SourceRegistry?,
) {
    private val lock = Any()
    private val generation = AtomicLong(0L)
    private var activeJob: Job? = null

    fun cancelActive() {
        generation.incrementAndGet()
        val toCancel = synchronized(lock) {
            val prev = activeJob
            activeJob = null
            prev
        }
        toCancel?.cancel()
    }

    suspend fun awaitPending() {
        while (true) {
            val current = synchronized(lock) { activeJob }
            if (current == null || current.isCompleted) return
            current.join()
        }
    }

    fun launchIfEligible(
        song: Song,
        entryPoint: String,
        previousQueueItemId: String?,
        immediateQueueItemId: String?,
        isSessionCurrent: () -> Boolean,
        isOfflineMode: () -> Boolean,
    ) {
        val registry = sourceRegistry
        if (!song.serverId.isPluginId || isOfflineMode() || registry == null) return
        val caps = registry.capabilitiesFor(song.serverId) ?: return
        val useHook = caps.supportsPlaybackContinuation
        val albumId = song.albumId?.trim()?.takeIf { it.isNotEmpty() }
        val useAlbumFallback = !useHook && song.expandAlbumOnSinglePlay && albumId != null
        if (!useHook && !useAlbumFallback) return

        val token = generation.incrementAndGet()
        val previousJob: Job?
        val launched: Job
        synchronized(lock) {
            previousJob = activeJob
            lateinit var job: Job
            job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val resolved = if (useHook) {
                        resolveViaHook(registry, song, entryPoint)
                    } else {
                        resolveViaAlbumFallback(registry, song, albumId!!)
                    } ?: return@launch
                    coroutineContext.ensureActive()
                    if (generation.get() != token || !isSessionCurrent()) return@launch
                    val songs = sanitizeContinuationSongs(song, resolved.first)
                    if (songs.isEmpty()) return@launch
                    val expectedQueueItemId = awaitCommittedQueueItemId(
                        song = song,
                        previousQueueItemId = previousQueueItemId,
                        immediateQueueItemId = immediateQueueItemId,
                        token = token,
                        isSessionCurrent = isSessionCurrent,
                    ) ?: return@launch
                    coroutineContext.ensureActive()
                    val liveCurrentId = playbackController.playbackState.value.queueSnapshot.currentItem?.queueItemId
                    if (liveCurrentId != expectedQueueItemId) return@launch
                    if (generation.get() != token || !isSessionCurrent()) return@launch
                    playbackController.appendContinuationSongs(
                        expectedCurrentQueueItemId = expectedQueueItemId,
                        songs = songs,
                        sourceContextUpdate = resolved.second,
                    )
                } finally {
                    synchronized(lock) {
                        if (activeJob === job) activeJob = null
                    }
                }
            }
            launched = job
            activeJob = job
            job.invokeOnCompletion {
                synchronized(lock) {
                    if (activeJob === job) activeJob = null
                }
            }
        }
        previousJob?.cancel()
        launched.start()
    }

    private suspend fun resolveViaHook(
        registry: SourceRegistry,
        song: Song,
        entryPoint: String,
    ): Pair<List<Song>, QueueSourceContext?>? {
        val result = runSuspendCatching {
            registry.getPlaybackContinuation(
                serverId = song.serverId,
                song = song,
                context = PluginPlaybackContinuationContext(
                    entryPoint = entryPoint,
                    maxItems = PLUGIN_PLAYBACK_MAX_TRACKS,
                ),
            ).getOrNull()
        }.getOrNull() ?: return null
        return result.songs to result.sourceContext
    }

    private suspend fun resolveViaAlbumFallback(
        registry: SourceRegistry,
        song: Song,
        albumId: String,
    ): Pair<List<Song>, QueueSourceContext?>? {
        val stubAlbum = Album(
            id = albumId,
            serverId = song.serverId,
            title = song.albumTitle?.takeIf { it.isNotBlank() } ?: song.title,
            displayArtist = song.displayAlbumArtist?.takeIf { it.isNotBlank() } ?: song.displayArtist,
            artistId = song.artistId,
            coverArtId = song.coverArtId,
        )
        val detail = runSuspendCatching {
            registry.getAlbumDetail(serverId = song.serverId, album = stubAlbum, page = 1).getOrNull()
        }.getOrNull() ?: return null
        val albumSongs = detail.songs
        val seedIndex = albumSongs.indexOfFirst { it.id == song.id }
        if (seedIndex < 0 || seedIndex >= albumSongs.lastIndex) return null
        val trailing = albumSongs.subList(seedIndex + 1, albumSongs.size)
        val context = QueueSourceContext(
            title = detail.album.title,
            type = QueueSourceType.ALBUM,
            sourceId = detail.album.id,
        )
        return trailing to context
    }

    private fun sanitizeContinuationSongs(seed: Song, candidates: List<Song>): List<Song> {
        if (candidates.isEmpty()) return emptyList()
        val seen = HashSet<Pair<ServerId, String>>(candidates.size + 1).apply { add(seed.serverId to seed.id) }
        return buildList(minOf(candidates.size, PLUGIN_PLAYBACK_MAX_TRACKS)) {
            for (item in candidates) {
                if (size >= PLUGIN_PLAYBACK_MAX_TRACKS) break
                if (seen.add(item.serverId to item.id)) add(item)
            }
        }
    }

    private suspend fun awaitCommittedQueueItemId(
        song: Song,
        previousQueueItemId: String?,
        immediateQueueItemId: String?,
        token: Long,
        isSessionCurrent: () -> Boolean,
    ): String? {
        if (immediateQueueItemId != null) return immediateQueueItemId
        fun PlaybackUiState.matchingQueueItemId(): String? =
            queueSnapshot.currentItem
                ?.takeIf {
                    it.song.serverId == song.serverId &&
                        it.song.id == song.id &&
                        it.queueItemId != previousQueueItemId
                }
                ?.queueItemId
        playbackController.playbackState.value.matchingQueueItemId()?.let { return it }
        return withTimeoutOrNull(COMMIT_WAIT_TIMEOUT_MS) {
            playbackController.playbackState
                .takeWhile { generation.get() == token && isSessionCurrent() }
                .mapNotNull { it.matchingQueueItemId() }
                .firstOrNull()
        }
    }

    private companion object {
        const val COMMIT_WAIT_TIMEOUT_MS = 5_000L
    }
}
