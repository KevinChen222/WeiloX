package com.amplayer.navidrome.core.playback

import androidx.annotation.MainThread
import androidx.media3.common.Player
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker

/**
 * Main-thread collaborator owned by [PlaybackEngine] that bridges [Player] lifecycle and timeline
 * events to [ScrobbleTracker].
 */
internal class ScrobblePlaybackSync(
    private val scrobbleTracker: ScrobbleTracker,
    private val currentQueueItemProvider: () -> PlaybackQueueItem?,
    private val resolveDurationMs: (Player, Song) -> Long,
) {
    private var scrobbleQueueItemId: String? = null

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
    }

    /**
     * Settles scrobble accounting for [outgoingQueueItemId] right before crossfade promotion
     * detaches the outgoing player.
     */
    @MainThread
    fun settleOutgoingTrackBeforeHandoff(
        outgoingQueueItemId: String,
        outgoingFinalPositionMs: Long?,
    ) {
        if (scrobbleQueueItemId == outgoingQueueItemId) {
            endScrobbleTrack(outgoingFinalPositionMs)
        }
    }

    @MainThread
    fun onQueueCleared(exo: Player?) {
        endScrobbleTrack(exo?.let(::scrobblePosition))
    }

    @MainThread
    fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo) {
        val oldId = oldPosition.mediaItem?.mediaId
        val newId = newPosition.mediaItem?.mediaId
        if (oldId != null && oldId == scrobbleQueueItemId) {
            if (newId != oldId) endScrobbleTrack(oldPosition.positionMs)
            else scrobbleTracker.onPositionDiscontinuity(oldPosition.positionMs, newPosition.positionMs)
        }
    }

    @MainThread
    fun onRepeatTransition() {
        // The discontinuity already sampled the end of the previous round.
        endScrobbleTrack()
    }

    @MainThread
    fun beforeInternalMutation(exo: Player?) {
        // A mutation can temporarily replace the current source (e.g. transcode offset seek).
        exo?.let(::scrobblePosition)?.let { positionMs ->
            scrobbleTracker.onPositionDiscontinuity(positionMs, positionMs)
        }
    }

    @MainThread
    fun syncPlayback(exo: Player, rebasePosition: Boolean = false) {
        val item = currentQueueItemProvider()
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
    }
}
