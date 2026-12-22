package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.LibraryPlayIntentCoordinator
import com.amplayer.navidrome.ui.PluginMutationNotice
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.common.resolveEpisodeResumePositionMs
import com.amplayer.navidrome.ui.plugin.PluginTrackListPaginationState
import kotlinx.coroutines.flow.StateFlow

/**
 * Coordinates podcast episode and latest-episode playback intents, resume-offset lookup,
 * sort-order-aware detail cache fast paths, and session/auth-revision writeback guards.
 */
internal class PodcastPlaybackCoordinator(
    private val activeServer: StateFlow<ServerConfig?>,
    private val playbackController: PlaybackController,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val playIntentCoordinator: LibraryPlayIntentCoordinator,
    private val detailCoordinator: DetailRouteCoordinator,
    private val pluginCoordinator: PluginLibraryCoordinator,
    private val sourceRegistry: SourceRegistry?,
    private val recordRecentlyPlayedPodcast: (Podcast) -> Unit,
    private val emitMutationNotice: (PluginMutationNotice) -> Unit,
    private val getString: (Int, Array<out Any>) -> String,
) {
    fun playPodcastEpisodes(
        podcast: Podcast,
        episodes: List<Song>,
        startIndex: Int = 0,
    ) {
        if (episodes.isEmpty()) return
        val clampedIndex = startIndex.coerceIn(0, episodes.lastIndex)
        val targetEpisode = episodes[clampedIndex]
        val resumeMs = resolveEpisodeResumePositionMs(
            episode = targetEpisode,
            resumeMap = pluginCoordinator.pluginLibraryState.value.episodeResumeMap,
        )
        val resolvedServer = podcast.serverId ?: targetEpisode.serverId
        val normalizedPodcast = if (podcast.serverId == null) podcast.copy(serverId = resolvedServer) else podcast
        playIntentCoordinator.commitDirectReplace {
            recordRecentlyPlayedPodcast(normalizedPodcast)
            playbackController.playPodcastEpisodes(
                podcast = normalizedPodcast,
                episodes = episodes,
                startIndex = clampedIndex,
                initialPositionMs = resumeMs,
            )
        }
    }

    fun playPodcastEpisode(
        episode: Song,
        fallbackPodcast: Podcast? = null,
    ) {
        val resumeMs = resolveEpisodeResumePositionMs(
            episode = episode,
            resumeMap = pluginCoordinator.pluginLibraryState.value.episodeResumeMap,
        )
        val meta = episode.podcastEpisodeMeta
        val derivedPodcast = fallbackPodcast ?: meta?.podcastId?.takeIf { it.isNotBlank() }?.let { pid ->
            Podcast(
                id = pid,
                title = meta.podcastTitle.ifBlank { episode.albumTitle ?: episode.title },
                host = episode.displayArtist,
                coverArt = episode.coverArtId,
                serverId = episode.serverId,
            )
        }
        playIntentCoordinator.commitDirectReplace {
            if (derivedPodcast != null) {
                recordRecentlyPlayedPodcast(derivedPodcast)
                playbackController.playPodcastEpisodes(
                    podcast = derivedPodcast,
                    episodes = listOf(episode),
                    startIndex = 0,
                    initialPositionMs = resumeMs,
                )
            } else {
                playbackController.playSongsAtPosition(
                    songs = listOf(episode),
                    startIndex = 0,
                    sourceContext = QueueSourceContext(
                        title = episode.albumTitle?.takeIf { it.isNotBlank() } ?: episode.title,
                        type = QueueSourceType.PODCAST,
                        sourceId = episode.id,
                    ),
                    shuffle = false,
                    initialPositionMs = resumeMs,
                )
            }
        }
    }

    fun playPodcastLatestByFetch(podcast: Podcast) {
        val serverId = podcast.serverId ?: activeServer.value?.id ?: return
        val normalized = if (podcast.serverId == null) podcast.copy(serverId = serverId) else podcast
        val key = DetailRouteKey(serverId = serverId, entityId = normalized.id)
        val cached = detailCoordinator.podcastDetailCache.snapshot(key, PluginPodcastDetail::podcast).detail
        val cachedSortOrder = detailCoordinator.podcastSortOrderSnapshot(key)
        val cachedPagination = detailCoordinator.podcastPaginationSnapshot(key)
        if (cached != null && cached.episodes.isNotEmpty()) {
            if (cachedSortOrder == PodcastEpisodeSortOrder.NEWEST_FIRST) {
                playPodcastEpisodes(cached.podcast, cached.episodes, startIndex = 0)
                return
            }
            if (cachedPagination != null && !cachedPagination.hasMoreSongs) {
                playPodcastEpisodes(
                    cached.podcast,
                    cached.episodes,
                    startIndex = cached.episodes.lastIndex,
                )
                return
            }
        }
        val registry = sourceRegistry ?: return
        val epoch = sessionCoordinator.currentEpoch()
        val expectedAuthRevision = if (serverId.isPluginId) {
            pluginCoordinator.pluginLibraryState.value
                .takeIf { it.serverId == serverId }
                ?.authRevision
        } else {
            null
        }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = {
                sessionCoordinator.isSessionCurrent(epoch, serverId) &&
                    isPluginAuthCurrent(serverId, expectedAuthRevision)
            },
            fetch = {
                registry.getPodcastDetail(
                    serverId = serverId,
                    podcast = normalized,
                    page = 1,
                    sortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
                ).getOrNull()
            },
            onCommit = { detail ->
                if (detail != null && detail.episodes.isNotEmpty()) {
                    if (detailCoordinator.podcastSortOrderSnapshot(key) == PodcastEpisodeSortOrder.NEWEST_FIRST) {
                        detailCoordinator.podcastDetailCache.putDetail(key, detail, PluginPodcastDetail::podcast)
                        detailCoordinator.updatePodcastPaginationState(key) {
                            PluginTrackListPaginationState.fromInitialPodcastDetail(detail)
                        }
                    }
                    recordRecentlyPlayedPodcast(detail.podcast)
                    val first = detail.episodes.first()
                    val resumeMs = resolveEpisodeResumePositionMs(
                        first,
                        pluginCoordinator.pluginLibraryState.value.episodeResumeMap,
                    )
                    playbackController.playPodcastEpisodes(
                        podcast = detail.podcast,
                        episodes = detail.episodes,
                        startIndex = 0,
                        initialPositionMs = resumeMs,
                    )
                } else {
                    emitMutationNotice(
                        PluginMutationNotice(getString(R.string.bm_podcast_load_failed, emptyArray()), isError = true),
                    )
                }
            },
        )
    }

    private fun isPluginAuthCurrent(serverId: ServerId, expectedAuthRevision: Long?): Boolean {
        if (expectedAuthRevision == null) return true
        val state = pluginCoordinator.pluginLibraryState.value
        return state.serverId != serverId || state.authRevision == expectedAuthRevision
    }
}
