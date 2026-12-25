package com.amplayer.navidrome.core.playback.autoplay

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Infinite radio autoplay controller.
 *
 * When autoplay is enabled, repeat mode is not [RepeatMode.ALL], and remaining tracks fall
 * to `<= 2`, queries [SourceRegistry] (`getSimilarSongs` then `getRandomSongs` when supported by
 * capabilities) and falls back to Room same-genre/random tracks for local-folder or full-catalog
 * mirrored libraries, deduplicating against the active queue and recent session history.
 */
class AutoplayRadioController(
    private val sourceRegistry: SourceRegistry? = null,
    private val libraryRepository: LibraryRepository? = null,
    private val triggerRemainingThreshold: Int = DEFAULT_TRIGGER_REMAINING_THRESHOLD,
    private val defaultBatchSize: Int = DEFAULT_BATCH_SIZE,
) {
    private val fetchMutex = Mutex()
    private val recentSessionSongIds = LinkedHashSet<String>()
    private val emptySeeds = LinkedHashMap<Pair<String, String>, Long>()

    fun supportsAutoplay(serverId: ServerId): Boolean {
        if (serverId.isLocalFolderId) return libraryRepository != null
        val caps = sourceRegistry?.capabilitiesFor(serverId) ?: return false
        return caps.supportsSimilarSongs ||
            caps.supportsRandomSongs ||
            (caps.supportsFullCatalogSync && libraryRepository != null)
    }

    fun shouldFetchMore(snapshot: PlaybackQueueSnapshot): Boolean {
        if (!snapshot.isAutoplayEnabled) return false
        if (snapshot.repeatMode == RepeatMode.ALL) return false
        if (snapshot.sourceContext?.type == QueueSourceType.PODCAST) return false
        if (snapshot.currentIndex < 0 || snapshot.items.isEmpty()) return false
        if (snapshot.currentItem?.song?.isPodcastEpisode == true) return false
        val remaining = (snapshot.items.size - 1 - snapshot.currentIndex).coerceAtLeast(0)
        return remaining <= triggerRemainingThreshold
    }

    fun recordPlayedSong(songId: String) {
        if (songId.isBlank()) return
        synchronized(recentSessionSongIds) {
            recentSessionSongIds.add(songId)
            while (recentSessionSongIds.size > MAX_SESSION_HISTORY) {
                val iterator = recentSessionSongIds.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
        }
    }

    fun clearSessionHistory() {
        synchronized(recentSessionSongIds) {
            recentSessionSongIds.clear()
        }
    }

    /**
     * Fetches the next deduplicated batch of autoplay songs for [snapshot], returning an empty
     * list if autoplay should not trigger or no candidates are available.
     */
    suspend fun fetchNextAutoplayTracks(
        snapshot: PlaybackQueueSnapshot,
        count: Int = defaultBatchSize,
    ): ImmutableList<Song> {
        if (!shouldFetchMore(snapshot)) return persistentListOf()
        val seedSong = snapshot.currentItem?.song ?: snapshot.items.lastOrNull()?.song
            ?: return persistentListOf()
        if (seedSong.isPodcastEpisode) return persistentListOf()

        return fetchMutex.withLock {
            val seed = seedSong.serverId.value to seedSong.id
            val now = System.nanoTime() / 1_000_000
            if (now < (emptySeeds[seed] ?: Long.MIN_VALUE)) return@withLock persistentListOf()
            val excludedIds = buildExcludedIds(snapshot)
            val caps = sourceRegistry?.capabilitiesFor(seedSong.serverId)

            if (!seedSong.serverId.isLocalFolderId && sourceRegistry != null && caps != null) {
                if (caps.supportsSimilarSongs) {
                    val similar = candidates {
                        sourceRegistry.getSimilarSongs(seedSong.serverId, seedSong, count).getOrDefault(persistentListOf())
                    }
                    val filteredSimilar = filterAndDeduplicate(similar, excludedIds)
                    if (filteredSimilar.isNotEmpty()) {
                        return@withLock filteredSimilar
                    }
                }

                if (caps.supportsRandomSongs) {
                    val genre = seedSong.primaryGenre?.takeIf { it.isNotBlank() }
                    val genreRandom = if (genre != null) {
                        candidates {
                            sourceRegistry.getRandomSongs(
                                serverId = seedSong.serverId,
                                request = PluginRandomSongsRequest(
                                    size = count,
                                    genre = genre,
                                    musicFolderId = seedSong.musicFolderId,
                                ),
                            ).getOrDefault(persistentListOf())
                        }
                    } else {
                        persistentListOf()
                    }
                    val filteredGenreRandom = filterAndDeduplicate(genreRandom, excludedIds)
                    if (filteredGenreRandom.isNotEmpty()) {
                        return@withLock filteredGenreRandom
                    }

                    val fallbackRandom = candidates {
                        sourceRegistry.getRandomSongs(
                            serverId = seedSong.serverId,
                            request = PluginRandomSongsRequest(
                                size = count,
                                genre = null,
                                musicFolderId = seedSong.musicFolderId,
                            ),
                        ).getOrDefault(persistentListOf())
                    }
                    val filteredFallback = filterAndDeduplicate(fallbackRandom, excludedIds)
                    if (filteredFallback.isNotEmpty()) {
                        return@withLock filteredFallback
                    }
                }
            }

            val allowRoomFallback = seedSong.serverId.isLocalFolderId || caps?.supportsFullCatalogSync == true
            val localFallback = if (allowRoomFallback && libraryRepository != null) {
                fetchRoomFallbackTracks(seedSong, excludedIds, count)
            } else {
                persistentListOf()
            }

            localFallback.also {
                if (it.isEmpty()) {
                    emptySeeds[seed] = System.nanoTime() / 1_000_000 + 60_000L
                    if (emptySeeds.size > MAX_SESSION_HISTORY) emptySeeds.remove(emptySeeds.keys.first())
                }
            }
        }
    }

    private suspend fun fetchRoomFallbackTracks(
        seedSong: Song,
        excludedIds: Set<String>,
        count: Int,
    ): ImmutableList<Song> {
        val repo = libraryRepository ?: return persistentListOf()
        val allSongs = candidates { repo.observeAllSongs(seedSong.serverId).firstOrNull().orEmpty() }
            .filter { !it.isPodcastEpisode && it.id !in excludedIds }
        if (allSongs.isEmpty()) return persistentListOf()

        val seedGenre = seedSong.primaryGenre?.trim()?.takeIf { it.isNotEmpty() }
        if (seedGenre != null) {
            val sameGenre = allSongs.filter { song ->
                song.primaryGenre?.trim().equals(seedGenre, ignoreCase = true) ||
                    song.genres.any { it.trim().equals(seedGenre, ignoreCase = true) }
            }
            if (sameGenre.isNotEmpty()) {
                return filterAndDeduplicate(sameGenre.shuffled().take(count), excludedIds)
            }
        }
        return filterAndDeduplicate(allSongs.shuffled().take(count), excludedIds)
    }

    private suspend fun candidates(load: suspend () -> List<Song>): List<Song> =
        runSuspendCatching { load() }.getOrDefault(emptyList())

    private fun buildExcludedIds(snapshot: PlaybackQueueSnapshot): Set<String> {
        val excluded = HashSet<String>(snapshot.items.size + MAX_SESSION_HISTORY)
        snapshot.items.forEach { excluded.add(it.song.id) }
        synchronized(recentSessionSongIds) {
            excluded.addAll(recentSessionSongIds)
        }
        return excluded
    }

    private fun filterAndDeduplicate(
        candidates: List<Song>,
        excludedIds: Set<String>,
    ): ImmutableList<Song> {
        if (candidates.isEmpty()) return persistentListOf()
        val seen = HashSet<String>(excludedIds)
        val result = ArrayList<Song>(candidates.size)
        for (song in candidates) {
            if (seen.add(song.id)) {
                result.add(song)
            }
        }
        return result.toImmutableList()
    }

    companion object {
        const val DEFAULT_TRIGGER_REMAINING_THRESHOLD: Int = 2
        const val DEFAULT_BATCH_SIZE: Int = 20
        private const val MAX_SESSION_HISTORY: Int = 200
    }
}
