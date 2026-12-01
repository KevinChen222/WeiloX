package com.amplayer.navidrome.core.database.search

import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeout

/**
 * Coordinates debounced reactive search with automatic cancellation of stale queries
 * and seamless online-to-offline FTS4 fallback.
 */
internal class SearchCoordinator(
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val onlineTimeoutMs: Long = DEFAULT_ONLINE_TIMEOUT_MS,
) {

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    fun search(
        queryFlow: Flow<String>,
        offlineOnly: Boolean,
        onlineSearch: suspend (query: String) -> SearchResults,
        offlineSearch: suspend (query: String) -> SearchResults,
        onOnlineResultsPersisted: suspend (SearchResults) -> Unit = {},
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

                emit(
                    SearchUiResult(
                        query = normalizedQuery,
                        results = SearchResults(),
                        source = SearchSource.ONLINE_SUBSONIC,
                        isLoading = true,
                    ),
                )

                val onlineAttempt = try {
                    val results = withTimeout(onlineTimeoutMs) {
                        onlineSearch(normalizedQuery)
                    }
                    Result.success(results)
                } catch (ce: CancellationException) {
                    // TimeoutCancellationException is a subclass of CancellationException;
                    // treat timeout as a recoverable fallback while rethrowing true cancellation.
                    if (ce is kotlinx.coroutines.TimeoutCancellationException) {
                        Result.failure(ce)
                    } else {
                        throw ce
                    }
                } catch (t: Throwable) {
                    Result.failure(t)
                }

                if (onlineAttempt.isSuccess) {
                    val onlineResults = onlineAttempt.getOrThrow()
                    runCatching { onOnlineResultsPersisted(onlineResults) }
                    emit(
                        SearchUiResult(
                            query = normalizedQuery,
                            results = onlineResults,
                            source = SearchSource.ONLINE_SUBSONIC,
                            isLoading = false,
                            errorMessage = null,
                        ),
                    )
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

    companion object {
        const val DEFAULT_DEBOUNCE_MS: Long = 300L
        const val DEFAULT_ONLINE_TIMEOUT_MS: Long = 8_000L
    }
}
