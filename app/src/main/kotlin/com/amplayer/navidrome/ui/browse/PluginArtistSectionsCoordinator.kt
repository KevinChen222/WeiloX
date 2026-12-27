package com.amplayer.navidrome.ui.browse

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginArtistPaginationMode
import com.amplayer.navidrome.core.source.PluginArtistSectionSpec
import com.amplayer.navidrome.core.source.PluginArtistSectionsResult
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.RouteDetailStateCache
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Per-section pagination state for a declarative plugin artist section, supporting either 1-based
 * page numbers or opaque cursors, stable-ID deduplication, and independent retry without
 * discarding sibling sections.
 */
@Immutable
data class PluginArtistSectionPaginationState(
    val sectionId: String,
    val itemType: PluginItemType,
    val items: ImmutableList<PluginShelfItem> = persistentListOf(),
    val paginationMode: PluginArtistPaginationMode = PluginArtistPaginationMode.PAGE,
    val nextPage: Int? = null,
    val nextCursor: String? = null,
    val isEnd: Boolean = true,
    val isLoadingMore: Boolean = false,
    val loadMoreError: String? = null,
    internal val seenCursors: ImmutableSet<String> = persistentSetOf(),
)

/**
 * Explicit lifecycle state distinguishing undeclared artist sections from loading, populated,
 * empty, and failed fetches.
 */
@Immutable
sealed interface PluginArtistSectionsLoadState {
    data object Undeclared : PluginArtistSectionsLoadState
    data object Loading : PluginArtistSectionsLoadState

    @Immutable
    data class Loaded(
        val result: PluginArtistSectionsResult,
        val sectionStates: ImmutableMap<String, PluginArtistSectionPaginationState> = persistentMapOf(),
    ) : PluginArtistSectionsLoadState

    data object Empty : PluginArtistSectionsLoadState

    @Immutable
    data class Error(val message: String) : PluginArtistSectionsLoadState
}

fun PluginShelfItem.stableArtistSectionItemId(): String = when (this) {
    is PluginShelfItem.SongItem -> "song:${song.id}"
    is PluginShelfItem.AlbumItem -> "album:${album.id}"
    is PluginShelfItem.ArtistItem -> "artist:${artist.id}"
    is PluginShelfItem.PlaylistItem -> "playlist:${playlist.id}"
    is PluginShelfItem.PodcastItem -> "podcast:${podcast.id}"
}

/**
 * Coordinates declarative plugin artist sections (`getArtistSections`) and independent per-section
 * pagination (`getArtistSectionItems`) with bounded in-memory LRU caching keyed by
 * `(serverId, artistId, authRevision, isLoggedIn)`, full staleness guards, and zero Room writes.
 */
internal class PluginArtistSectionsCoordinator(
    private val scope: CoroutineScope,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val sourceRegistry: SourceRegistry?,
    private val isOfflineMode: () -> Boolean,
    private val currentAuthScope: (ServerId) -> Pair<Long, Boolean> = { 0L to false },
    private val formatError: (Throwable) -> String = { it.message ?: "Failed to load artist sections" },
    private val cacheLimit: Int = BROWSE_DETAIL_CACHE_LIMIT,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class CacheKey(val serverId: ServerId, val artistId: String, val authRevision: Long, val isLoggedIn: Boolean)
    private data class SectionJobKey(val serverId: ServerId, val artistId: String, val sectionId: String)
    private data class CacheSnapshot(val entries: Map<CacheKey, PluginArtistSectionsLoadState> = emptyMap(), val generation: Long = 0L)

    private val cacheFlow = MutableStateFlow(CacheSnapshot())
    private val freshnessIndex = PluginSwrTimestampIndex<CacheKey>(maxEntries = cacheLimit, clockMs = clockMs)
    private val sectionJobs = ConcurrentHashMap<DetailRouteKey, Job>()
    private val sectionTokens = ConcurrentHashMap<DetailRouteKey, AtomicLong>()
    private val pageJobs = ConcurrentHashMap<SectionJobKey, Job>()
    private val pageTokens = ConcurrentHashMap<SectionJobKey, AtomicLong>()

    internal val cacheSizeForTest: Int get() = cacheFlow.value.entries.size

    fun observeArtistSections(serverId: ServerId, artistId: String): StateFlow<PluginArtistSectionsLoadState> =
        cacheFlow.mapBrowseState { snapshot ->
            val (authRevision, isLoggedIn) = currentAuthScope(serverId)
            snapshot.entries[CacheKey(serverId, artistId, authRevision, isLoggedIn)]
                ?: PluginArtistSectionsLoadState.Undeclared
        }

    fun ensureLoaded(serverId: ServerId, artist: Artist, force: Boolean = false) {
        if (!serverId.isPluginId || artist.id.isBlank()) return
        val epoch = sessionCoordinator.currentEpoch()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return

        val (authRevision, isLoggedIn) = currentAuthScope(serverId)
        val cacheKey = CacheKey(serverId, artist.id, authRevision, isLoggedIn)
        val registry = sourceRegistry
        if (registry?.capabilitiesFor(serverId)?.supportsArtistSections != true) {
            putState(cacheKey, PluginArtistSectionsLoadState.Undeclared)
            return
        }

        val routeKey = DetailRouteKey(serverId = serverId, entityId = artist.id)
        val existing = cacheFlow.value.entries[cacheKey]
        if (!force) {
            val fresh = freshnessIndex.isFresh(cacheKey, freshTtlMs = RouteDetailStateCache.FRESH_TTL_MS)
            if ((existing is PluginArtistSectionsLoadState.Loaded || existing is PluginArtistSectionsLoadState.Empty) && fresh) return
            if (sectionJobs[routeKey]?.isActive == true && (existing is PluginArtistSectionsLoadState.Loading || existing is PluginArtistSectionsLoadState.Loaded)) return
        }
        val preserveLoadedDuringRefresh = existing is PluginArtistSectionsLoadState.Loaded
        if (isOfflineMode()) {
            if (!preserveLoadedDuringRefresh) {
                putState(cacheKey, PluginArtistSectionsLoadState.Error(formatError(IllegalStateException("Offline"))))
            }
            return
        }

        cancelSectionPages(serverId, artist.id)
        val token = sectionTokens.computeIfAbsent(routeKey) { AtomicLong(0L) }.incrementAndGet()
        sectionJobs.remove(routeKey)?.cancel()
        if (!preserveLoadedDuringRefresh) {
            putState(cacheKey, PluginArtistSectionsLoadState.Loading)
        }

        val job = scope.launch {
            try {
                val outcome = runSuspendCatching { registry.getArtistSections(serverId, artist).getOrThrow() }
                if (!isRouteCurrent(epoch, serverId, routeKey, token, authRevision, isLoggedIn)) return@launch
                outcome.onSuccess { result ->
                    val next = if (result == null || result.isEmpty) {
                        PluginArtistSectionsLoadState.Empty
                    } else {
                        PluginArtistSectionsLoadState.Loaded(result, buildInitialSectionStates(result.sections))
                    }
                    if (!force && preserveLoadedDuringRefresh && next is PluginArtistSectionsLoadState.Empty) {
                        return@onSuccess
                    }
                    freshnessIndex.record(cacheKey)
                    putState(cacheKey, next)
                }.onFailure { err ->
                    if (!preserveLoadedDuringRefresh || force) {
                        putState(cacheKey, PluginArtistSectionsLoadState.Error(formatError(err)))
                    }
                }
            } finally {
                clearRootLoadingIfCurrent(cacheKey, routeKey, token)
            }
        }
        if (sectionTokens[routeKey]?.get() == token) sectionJobs[routeKey] = job else job.cancel()
        // Ensures job map and loading state clear even if cancelled before the coroutine body runs.
        job.invokeOnCompletion {
            sectionJobs.remove(routeKey, job)
            clearRootLoadingIfCurrent(cacheKey, routeKey, token)
        }
    }

    fun loadMoreSection(serverId: ServerId, artist: Artist, sectionId: String) {
        if (!serverId.isPluginId || artist.id.isBlank() || sectionId.isBlank()) return
        val epoch = sessionCoordinator.currentEpoch()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        val registry = sourceRegistry ?: return
        if (registry.capabilitiesFor(serverId)?.supportsArtistSectionItems != true || isOfflineMode()) return

        val (authRevision, isLoggedIn) = currentAuthScope(serverId)
        val cacheKey = CacheKey(serverId, artist.id, authRevision, isLoggedIn)
        val loaded = cacheFlow.value.entries[cacheKey] as? PluginArtistSectionsLoadState.Loaded ?: return
        val current = loaded.sectionStates[sectionId] ?: return
        if (current.isLoadingMore || current.isEnd) return

        val requestCursor: String?
        val requestPage: Int
        if (current.paginationMode == PluginArtistPaginationMode.CURSOR) {
            val cursor = current.nextCursor?.trim()?.takeIf { it.isNotEmpty() }
            if (cursor == null || cursor in current.seenCursors) {
                updateLoadedSection(cacheKey, sectionId) { it.copy(isEnd = true, nextCursor = null, isLoadingMore = false) }
                return
            }
            requestCursor = cursor
            requestPage = 1
        } else {
            val page = current.nextPage?.takeIf { it >= 1 } ?: return
            requestCursor = null
            requestPage = page
        }

        val jobKey = SectionJobKey(serverId, artist.id, sectionId)
        val token = pageTokens.computeIfAbsent(jobKey) { AtomicLong(0L) }.incrementAndGet()
        pageJobs.remove(jobKey)?.cancel()
        updateLoadedSection(cacheKey, sectionId) { it.copy(isLoadingMore = true, loadMoreError = null) }

        val job = scope.launch {
            try {
                val outcome = runSuspendCatching {
                    registry.getArtistSectionItems(serverId, artist, sectionId, current.itemType, requestPage, requestCursor)
                        .getOrThrow()
                }
                if (!isPageCurrent(epoch, serverId, jobKey, token, authRevision, isLoggedIn)) return@launch
                outcome.onSuccess { pageResult ->
                    updateLoadedSection(cacheKey, sectionId) { existing ->
                        val seenIds = existing.items.mapTo(HashSet(existing.items.size)) { it.stableArtistSectionItemId() }
                        val newItems = pageResult.items.filter { seenIds.add(it.stableArtistSectionItemId()) }
                        val updatedCursors = if (requestCursor != null) (existing.seenCursors + requestCursor).toImmutableSet() else existing.seenCursors
                        val incomingCursor = pageResult.nextCursor?.trim()?.takeIf { it.isNotEmpty() }
                        val repeatedCursor = incomingCursor != null && (incomingCursor == requestCursor || incomingCursor in updatedCursors)
                        val isCursorMode = existing.paginationMode == PluginArtistPaginationMode.CURSOR
                        val reachedEnd = pageResult.isEnd || pageResult.items.isEmpty() || newItems.isEmpty() ||
                            (isCursorMode && (incomingCursor == null || repeatedCursor))
                        existing.copy(
                            items = (existing.items + newItems).toImmutableList(),
                            nextPage = if (reachedEnd || isCursorMode) null else (pageResult.nextPage ?: (requestPage + 1)),
                            nextCursor = if (reachedEnd || !isCursorMode) null else incomingCursor,
                            isEnd = reachedEnd,
                            isLoadingMore = false,
                            loadMoreError = null,
                            seenCursors = updatedCursors,
                        )
                    }
                }.onFailure { err ->
                    updateLoadedSection(cacheKey, sectionId) { it.copy(isLoadingMore = false, loadMoreError = formatError(err)) }
                }
            } finally {
                clearSectionLoadingIfCurrent(cacheKey, jobKey, token)
            }
        }
        if (pageTokens[jobKey]?.get() == token) pageJobs[jobKey] = job else job.cancel()
        job.invokeOnCompletion {
            pageJobs.remove(jobKey, job)
            clearSectionLoadingIfCurrent(cacheKey, jobKey, token)
        }
    }

    fun retrySection(serverId: ServerId, artist: Artist, sectionId: String) {
        val (authRevision, isLoggedIn) = currentAuthScope(serverId)
        when (cacheFlow.value.entries[CacheKey(serverId, artist.id, authRevision, isLoggedIn)]) {
            is PluginArtistSectionsLoadState.Loaded -> loadMoreSection(serverId, artist, sectionId)
            is PluginArtistSectionsLoadState.Error -> ensureLoaded(serverId, artist, force = true)
            else -> ensureLoaded(serverId, artist, force = false)
        }
    }

    fun onAuthStateChanged(serverId: ServerId) {
        freshnessIndex.invalidateWhere { it.serverId == serverId }
        sectionTokens.forEach { (key, token) -> if (key.serverId == serverId) token.incrementAndGet() }
        pageTokens.forEach { (key, token) -> if (key.serverId == serverId) token.incrementAndGet() }
        sectionJobs.keys.filter { it.serverId == serverId }.forEach { sectionJobs.remove(it)?.cancel() }
        pageJobs.keys.filter { it.serverId == serverId }.forEach { pageJobs.remove(it)?.cancel() }
        // Bump generation and clear any in-flight loading markers for the changed server so
        // observers re-evaluate currentAuthScope without leaving stale Loading flags behind.
        clearLoadingFlags(serverFilter = serverId, bumpGeneration = true)
    }

    suspend fun awaitPendingForTest() {
        sectionJobs.values.toList().forEach { it.join() }
        pageJobs.values.toList().forEach { it.join() }
    }

    fun cancelAll() {
        sectionTokens.values.forEach { it.incrementAndGet() }
        pageTokens.values.forEach { it.incrementAndGet() }
        sectionJobs.values.toList().forEach { it.cancel() }
        sectionJobs.clear()
        pageJobs.values.toList().forEach { it.cancel() }
        pageJobs.clear()
        clearLoadingFlags(serverFilter = null, bumpGeneration = false)
    }

    fun clearAll() {
        cancelAll()
        freshnessIndex.clear()
        cacheFlow.value = CacheSnapshot(generation = cacheFlow.value.generation + 1L)
    }

    private fun clearLoadingFlags(serverFilter: ServerId?, bumpGeneration: Boolean) {
        cacheFlow.update { snap ->
            val cleaned = LinkedHashMap<CacheKey, PluginArtistSectionsLoadState>(snap.entries.size)
            for ((k, v) in snap.entries) {
                val matches = serverFilter == null || k.serverId == serverFilter
                if (!matches) {
                    cleaned[k] = v
                } else when (v) {
                    is PluginArtistSectionsLoadState.Loading -> Unit
                    is PluginArtistSectionsLoadState.Loaded -> {
                        val hasLoadingSection = v.sectionStates.values.any { it.isLoadingMore }
                        if (!hasLoadingSection) {
                            cleaned[k] = v
                        } else {
                            val reset = LinkedHashMap<String, PluginArtistSectionPaginationState>(v.sectionStates.size)
                            for ((secId, secState) in v.sectionStates) {
                                reset[secId] = if (secState.isLoadingMore) secState.copy(isLoadingMore = false) else secState
                            }
                            cleaned[k] = v.copy(sectionStates = reset.toImmutableMap())
                        }
                    }
                    else -> cleaned[k] = v
                }
            }
            snap.copy(
                entries = cleaned,
                generation = if (bumpGeneration) snap.generation + 1L else snap.generation,
            )
        }
    }

    private fun buildInitialSectionStates(
        sections: List<PluginArtistSectionSpec>,
    ): ImmutableMap<String, PluginArtistSectionPaginationState> = buildMap {
        for (spec in sections) {
            val deduped = spec.items.distinctBy { it.stableArtistSectionItemId() }.toImmutableList()
            val isCursor = spec.paginationMode == PluginArtistPaginationMode.CURSOR
            val canLoadMore = !spec.isEnd && (if (isCursor) !spec.nextCursor.isNullOrBlank() else (spec.nextPage ?: 2) >= 1)
            put(
                spec.id,
                PluginArtistSectionPaginationState(
                    sectionId = spec.id,
                    itemType = spec.itemType,
                    items = deduped,
                    paginationMode = spec.paginationMode,
                    nextPage = if (canLoadMore && !isCursor) (spec.nextPage ?: 2) else null,
                    nextCursor = if (canLoadMore && isCursor) spec.nextCursor else null,
                    isEnd = !canLoadMore,
                ),
            )
        }
    }.toImmutableMap()

    private fun cancelSectionPages(serverId: ServerId, artistId: String) {
        pageTokens.forEach { (key, token) -> if (key.serverId == serverId && key.artistId == artistId) token.incrementAndGet() }
        pageJobs.keys.filter { it.serverId == serverId && it.artistId == artistId }.forEach { pageJobs.remove(it)?.cancel() }
    }

    private fun isRouteCurrent(epoch: Long, serverId: ServerId, key: DetailRouteKey, token: Long, authRev: Long, loggedIn: Boolean): Boolean =
        sessionCoordinator.isSessionCurrent(epoch, serverId) && sectionTokens[key]?.get() == token && currentAuthScope(serverId) == (authRev to loggedIn)

    private fun isPageCurrent(epoch: Long, serverId: ServerId, key: SectionJobKey, token: Long, authRev: Long, loggedIn: Boolean): Boolean =
        sessionCoordinator.isSessionCurrent(epoch, serverId) && pageTokens[key]?.get() == token && currentAuthScope(serverId) == (authRev to loggedIn)

    private fun putState(key: CacheKey, state: PluginArtistSectionsLoadState) {
        cacheFlow.update { snap -> snap.copy(entries = RouteDetailStateCache.putBounded(snap.entries, key, state, cacheLimit)) }
    }

    private fun updateLoadedSection(key: CacheKey, sectionId: String, transform: (PluginArtistSectionPaginationState) -> PluginArtistSectionPaginationState) {
        cacheFlow.update { snap ->
            val loaded = snap.entries[key] as? PluginArtistSectionsLoadState.Loaded ?: return@update snap
            val current = loaded.sectionStates[sectionId] ?: return@update snap
            val updated = LinkedHashMap(loaded.sectionStates).apply { put(sectionId, transform(current)) }
            snap.copy(entries = RouteDetailStateCache.putBounded(snap.entries, key, loaded.copy(sectionStates = updated.toImmutableMap()), cacheLimit))
        }
    }

    private fun clearRootLoadingIfCurrent(key: CacheKey, routeKey: DetailRouteKey, token: Long) {
        if (sectionTokens[routeKey]?.get() != token) return
        cacheFlow.update { snap ->
            if (snap.entries[key] is PluginArtistSectionsLoadState.Loading) {
                snap.copy(entries = snap.entries - key)
            } else {
                snap
            }
        }
    }

    private fun clearSectionLoadingIfCurrent(key: CacheKey, jobKey: SectionJobKey, token: Long) {
        if (pageTokens[jobKey]?.get() != token) return
        updateLoadedSection(key, jobKey.sectionId) { if (it.isLoadingMore) it.copy(isLoadingMore = false) else it }
    }
}
