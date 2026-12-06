package com.amplayer.navidrome.core.database.search

import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.database.repository.FreshRequestCache
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coordinates debounced reactive search with automatic cancellation of stale queries
 * and seamless online-to-offline FTS4 fallback.
 */
internal class SearchCoordinator(
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val onlineTimeoutMs: Long = DEFAULT_ONLINE_TIMEOUT_MS,
    ttlMs: Long? = null,
    clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val generationProvider: () -> Long = { 0L },
) {
    data class Scope(val serverId: ServerId, val musicFolderId: String?)
    private data class Key(val scope: Scope?, val query: String)
    private class PersistFailure(val results: SearchResults, cause: Exception) : Exception(cause)

    private val generationLock = Any()
    private var lastObservedGeneration: Long = generationProvider()
    private val onlineResultsCache = FreshRequestCache<Key, SearchResults>(
        ttlMsProvider = { ttlMs ?: CacheRuntimePolicy.ttlMs(CacheResourceKind.SEARCH_SNAPSHOT) },
        clockMs = clockMs,
    )

    fun invalidate(serverId: ServerId) = onlineResultsCache.invalidate { it.scope?.serverId == serverId }

    private fun syncGeneration(): Long {
        val current = generationProvider()
        val changed = synchronized(generationLock) {
            if (current != lastObservedGeneration) {
                lastObservedGeneration = current
                true
            } else {
                false
            }
        }
        if (changed) {
            onlineResultsCache.invalidateAll()
        }
        return current
    }

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    fun search(
        queryFlow: Flow<String>,
        offlineOnly: Boolean,
        onlineSearch: suspend (query: String) -> SearchResults,
        offlineSearch: suspend (query: String) -> SearchResults,
        onOnlineResultsPersisted: suspend (SearchResults) -> Unit = {},
        scope: Scope? = null,
        onlineFusionSearch: (suspend (query: String) -> SearchResults)? = null,
    ): Flow<SearchUiResult> = queryFlow
        .map { it.trim() }
        .debounce(debounceMs)
        .distinctUntilChanged()
        .flatMapLatest { normalizedQuery ->
            flow {
                if (normalizedQuery.isEmpty()) {
                    emit(
                        SearchUiResult(
                            query = "",
                            results = SearchResults(),
                            source = if (offlineOnly) SearchSource.OFFLINE_FTS else SearchSource.ONLINE_SUBSONIC,
                            isLoading = false,
                            errorMessage = null,
                        ),
                    )
                    return@flow
                }

                if (offlineOnly) {
                    emit(
                        SearchUiResult(
                            query = normalizedQuery,
                            results = SearchResults(),
                            source = SearchSource.OFFLINE_FTS,
                            isLoading = true,
                        ),
                    )
                    val offlineResults = offlineSearch(normalizedQuery)
                    emit(
                        SearchUiResult(
                            query = normalizedQuery,
                            results = offlineResults,
                            source = SearchSource.OFFLINE_FTS,
                            isLoading = false,
                        ),
                    )
                    return@flow
                }

                val startGen = syncGeneration()
                val key = Key(scope, normalizedQuery)
                fun onlineResult(results: SearchResults) = SearchUiResult(
                    query = normalizedQuery,
                    results = results,
                    source = SearchSource.ONLINE_SUBSONIC,
                )
                suspend fun fusedOnlineResult(results: SearchResults): SearchUiResult {
                    val local = try {
                        (onlineFusionSearch ?: offlineSearch)(normalizedQuery)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        SearchResults()
                    }
                    return onlineResult(mergeSearchResults(results, local))
                }
                onlineResultsCache.peek(key)?.let { cached ->
                    emit(fusedOnlineResult(cached))
                    return@flow
                }
                emit(
                    SearchUiResult(
                        query = normalizedQuery,
                        results = SearchResults(),
                        source = SearchSource.ONLINE_SUBSONIC,
                        isLoading = true,
                    ),
                )

                val onlineAttempt = try {
                    Result.success(onlineResultsCache.load(key) {
                        val results = withTimeoutOrNull(onlineTimeoutMs) { onlineSearch(normalizedQuery) }
                            ?: error("Online search timed out")
                        if (generationProvider() == startGen) {
                            try {
                                onOnlineResultsPersisted(results)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                throw PersistFailure(results, e)
                            }
                        } else {
                            onlineResultsCache.invalidateAll()
                        }
                        results
                    })
                } catch (e: PersistFailure) {
                    Result.success(e.results)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }

                if (onlineAttempt.isSuccess) {
                    emit(fusedOnlineResult(onlineAttempt.getOrThrow()))
                } else {
                    val failure = onlineAttempt.exceptionOrNull()
                    val offlineResults = offlineSearch(normalizedQuery)
                    emit(
                        SearchUiResult(
                            query = normalizedQuery,
                            results = offlineResults,
                            source = SearchSource.OFFLINE_FTS,
                            isLoading = false,
                            errorMessage = failure?.message ?: "Offline fallback",
                        ),
                    )
                }
            }
        }

    private fun mergeSearchResults(primary: SearchResults, local: SearchResults): SearchResults = SearchResults(
        artists = mergeById(primary.artists, local.artists) { it.id }.toImmutableList(),
        albums = mergeById(primary.albums, local.albums) { it.id }.toImmutableList(),
        songs = mergeById(primary.songs, local.songs) { it.id }.toImmutableList(),
    )

    private fun <T, K> mergeById(
        primary: List<T>,
        secondary: List<T>,
        keySelector: (T) -> K,
    ): List<T> {
        val merged = LinkedHashMap<K, T>(primary.size + secondary.size)
        primary.forEach { merged.putIfAbsent(keySelector(it), it) }
        secondary.forEach { merged.putIfAbsent(keySelector(it), it) }
        return merged.values.toList()
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS: Long = 300L
        const val DEFAULT_ONLINE_TIMEOUT_MS: Long = 8_000L
    }
}
