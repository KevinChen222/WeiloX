package com.amplayer.navidrome.ui

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf

@Immutable
data class PodcastSubscribeState(
    val showSubscribeAction: Boolean = false,
    val isSubscribed: Boolean = false,
    val onToggleSubscribe: ((Podcast) -> Unit)? = null,
)

@Immutable
data class PodcastEpisodeDisplayState(
    val sortOrder: PodcastEpisodeSortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
    val onSelectSortOrder: (PodcastEpisodeSortOrder) -> Unit = {},
    val episodeResumeMap: ImmutableMap<String, EpisodeResumeProgress> = persistentMapOf(),
)

@Immutable
data class PodcastDetailActions(
    val onPlayEpisodes: (Podcast, List<Song>, startIndex: Int) -> Unit,
    val onPlayLatestEpisode: ((Podcast) -> Unit)? = null,
    val onGoToArtists: ((ServerId, ImmutableList<ArtistRef>) -> Unit)? = null,
)
