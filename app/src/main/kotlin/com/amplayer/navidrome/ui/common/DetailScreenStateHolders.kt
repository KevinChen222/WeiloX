package com.amplayer.navidrome.ui.common

import androidx.compose.runtime.Immutable

/**
 * Page-agnostic pagination state shared across detail screens (Album, Playlist, Podcast).
 */
@Immutable
data class DetailPaginationState(
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val loadMoreError: String? = null,
    val onLoadMore: (() -> Unit)? = null,
)

/**
 * Page-agnostic active-track highlight state shared across detail screens.
 */
@Immutable
data class DetailPlaybackState(
    val currentPlayingSongId: String? = null,
    val isPlaying: Boolean = false,
)
