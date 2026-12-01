package com.amplayer.navidrome.core.database

import com.amplayer.navidrome.core.subsonic.model.SearchResults

/**
 * Indicates whether a [SearchUiResult] came from live OpenSubsonic `search3` or local Room FTS4.
 */
enum class SearchSource {
    ONLINE_SUBSONIC,
    OFFLINE_FTS,
}

/**
 * Immutable UI state emitted by [LibraryRepository.search].
 */
data class SearchUiResult(
    val query: String,
    val results: SearchResults = SearchResults(),
    val source: SearchSource = SearchSource.OFFLINE_FTS,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)
