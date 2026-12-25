package com.amplayer.navidrome.core.playback

import androidx.annotation.MainThread
import androidx.media3.common.Player
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.playback.sync.RecommendationListenResult
import com.amplayer.navidrome.core.playback.sync.RecommendationListenTracker
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import kotlinx.coroutines.Deferred

/**
 * Main-thread collaborator owned by [PlaybackEngine] that bridges [Player] lifecycle and timeline
 * events to [ScrobbleTracker] and [RecommendationListenTracker].
 */
internal class ScrobbleRecommendationSync(
    private val scrobbleTracker: ScrobbleTracker,
    hasRecommendationStore: Boolean,
    elapsedRealtimeMsProvider: () -> Long,
    private val captureRecommendationToken: (ServerId) -> Deferred<String?>?,
    private val recordRecommendationListen: (Deferred<String?>, RecommendationListenResult) -> Unit,
    private val currentQueueItemProvider: () -> PlaybackQueueItem?,
    private val resolveDurationMs: (Player, Song) -> Long,
) {
    private var scrobbleQueueItemId: String? = null
    private var recommendationQueueItemId: String? = null
    private var recommendationToken: Deferred<String?>? = null
    private val recommendationListen: RecommendationListenTracker? = if (hasRecommendationStore) {
        RecommendationListenTracker(elapsedMs = elapsedRealtimeMsProvider) { result ->
            recommendationToken?.let { token -> recordRecommendationListen(token, result) }
        }
    } else {
        null
    }

    @MainThread
    fun isTrackingRecommendationItem(queueItemId: String): Boolean =
        recommendationQueueItemId == queueItemId

    @MainThread
    fun settlePlaybackInterruption(exo: Player?, isInternalMutation: Boolean) {
        val player = exo ?: return
        if (!isInternalMutation && !player.isPlaying && scrobblePosition(player) != null) {
            samplePlayback(player)
        }
    }

    @MainThread
    fun onPlayerStoppedOrEnded(exo: Player?) {
        endScrobbleTrack(exo?.let(::scrobblePosition))
        // A seek to the end can also enter ENDED; do not start a new round on seek back.
        recommendationListen?.pause(exo?.let(::recommendationPosition))
    }

    /**
     * Settles scrobble and recommendation accounting for [outgoingQueueItemId] right before
     * crossfade promotion detaches the outgoing player (including post-`AUTO_TRANSITION` rescue
     * where `oldExo.currentMediaItem` has already moved to the next track, and explicit skips).
     */
    @MainThread
    fun settleOutgoingTrackBeforeHandoff(
        outgoingQueueItemId: String,
        outgoingFinalPositionMs: Long?,
        userSkip: Boolean,
    ) {
        if (scrobbleQueueItemId == outgoingQueueItemId) {
            endScrobbleTrack(outgoingFinalPositionMs)
        }
        if (recommendationQueueItemId == outgoingQueueItemId) {
            finishRecommendationListen(
                finalPositionMs = outgoingFinalPositionMs,
                userSkip = userSkip,
            )
        }
    }

    @MainThread
    fun onQueueCleared(exo: Player?) {
        endScrobbleTrack(exo?.let(::scrobblePosition))
        finishRecommendationListen(exo?.let(::recommendationPosition))
    }

    @MainThread
    fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo) {
        val oldId = oldPosition.mediaItem?.mediaId
        val newId = newPosition.mediaItem?.mediaId
        if (oldId != null && oldId == scrobbleQueueItemId) {
            if (newId != oldId) endScrobbleTrack(oldPosition.positionMs)
            else scrobbleTracker.onPositionDiscontinuity(oldPosition.positionMs, newPosition.positionMs)
        }
        if (oldId != null && oldId == recommendationQueueItemId) {
            if (newId != oldId) finishRecommendationListen(oldPosition.positionMs)
            else recommendationListen?.discontinuity(oldPosition.positionMs, newPosition.positionMs)
        }
    }

    @MainThread
    fun onRepeatTransition() {
        // The discontinuity already sampled the end of the previous round.
        endScrobbleTrack()
        finishRecommendationListen(replay = true)
    }

    @MainThread
    fun finishRecommendationListen(
        finalPositionMs: Long? = null,
        userSkip: Boolean = false,
        replay: Boolean = false,
    ) {
        recommendationListen?.finish(finalPositionMs, userSkip, replay)
        recommendationQueueItemId = null
        recommendationToken = null
    }

    @MainThread
    fun beforeInternalMutation(exo: Player?) {
        // A mutation can temporarily replace the current source (e.g. transcode offset seek).
        exo?.let(::scrobblePosition)?.let { positionMs ->
            scrobbleTracker.onPositionDiscontinuity(positionMs, positionMs)
        }
        recommendationListen?.pause(exo?.let(::recommendationPosition))
    }

    @MainThread
    fun syncPlayback(exo: Player, rebasePosition: Boolean = false) {
        val item = currentQueueItemProvider()
        syncRecommendationRound(exo, item)
        if (item == null || item.song.isPodcastEpisode || exo.currentMediaItem?.mediaId != item.queueItemId ||
            exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED
        ) {
            endScrobbleTrack(scrobblePosition(exo))
            return
        }
        if (scrobbleQueueItemId != item.queueItemId) {
            scrobbleTracker.onTrackSelected(item.song)
            scrobbleQueueItemId = item.queueItemId
        }
        samplePlayback(exo, rebasePosition)
    }

    @MainThread
    fun onProgressTick(
        exo: Player,
        isInternalMutation: Boolean,
        song: Song?,
        minPollIntervalMs: Long,
    ): Long? {
        if (isInternalMutation || scrobblePosition(exo) == null) return null
        samplePlayback(exo)
        return if (song != null &&
            scrobbleTracker.supportsScrobble(song.serverId) &&
            !song.isPodcastEpisode &&
            !scrobbleTracker.hasSubmittedCurrentTrack
        ) {
            val thresholdMs = ScrobbleTracker.computeSubmissionThresholdMs(resolveDurationMs(exo, song))
            (thresholdMs - scrobbleTracker.currentAccumulatedListenMs).coerceAtLeast(minPollIntervalMs)
        } else {
            null
        }
    }

    private fun scrobblePosition(exo: Player): Long? {
        val trackedId = scrobbleQueueItemId ?: return null
        return exo.currentPosition.takeIf { exo.currentMediaItem?.mediaId == trackedId }
    }

    private fun endScrobbleTrack(finalPositionMs: Long? = null) {
        scrobbleTracker.onTrackEnded(finalPositionMs)
        scrobbleQueueItemId = null
    }

    private fun recommendationPosition(exo: Player): Long? {
        val trackedId = recommendationQueueItemId ?: return null
        return exo.currentPosition.takeIf { exo.currentMediaItem?.mediaId == trackedId }
    }

    private fun syncRecommendationRound(exo: Player, item: PlaybackQueueItem?) {
        val tracker = recommendationListen ?: return
        if (item != null && item.song.isPodcastEpisode) {
            finishRecommendationListen(recommendationPosition(exo))
            return
        }
        if (recommendationQueueItemId != item?.queueItemId) finishRecommendationListen(recommendationPosition(exo))
        if (item == null || exo.currentMediaItem?.mediaId != item.queueItemId ||
            exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED
        ) {
            // Rebuild, retry or seek can stop the sample without ending the logical round.
            tracker.pause(recommendationPosition(exo))
        } else if (recommendationQueueItemId == null) {
            tracker.select(item.song.serverId, item.song.id, item.song.durationMs)
            recommendationQueueItemId = item.queueItemId
            recommendationToken = captureRecommendationToken(item.song.serverId)
        }
    }

    private fun samplePlayback(exo: Player, rebasePosition: Boolean = false) {
        val song = currentQueueItemProvider()?.song ?: return
        val positionMs = exo.currentPosition
        val durationMs = resolveDurationMs(exo, song)
        val speed = exo.playbackParameters.speed
        scrobbleTracker.onPlaybackSample(
            positionMs = positionMs,
            isPlaying = exo.isPlaying,
            wantsPlayback = exo.playWhenReady && exo.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            durationMs = durationMs,
            speed = speed,
            rebasePosition = rebasePosition,
        )
        val recommendationId = recommendationQueueItemId
        if (recommendationId != null && exo.currentMediaItem?.mediaId == recommendationId) {
            recommendationListen?.sample(positionMs, exo.isPlaying, durationMs, speed, rebasePosition)
        }
    }
}
