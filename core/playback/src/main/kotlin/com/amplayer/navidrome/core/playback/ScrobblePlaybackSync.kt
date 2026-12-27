package com.amplayer.navidrome.core.playback

import androidx.annotation.MainThread
import androidx.media3.common.Player
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleSourceContext
import com.amplayer.navidrome.core.source.ScrobbleSourceType

/**
 * Main-thread collaborator owned by [PlaybackEngine] that bridges [Player] lifecycle, queue
 * source attribution, and timeline events to [ScrobbleTracker].
 */
internal class ScrobblePlaybackSync(
    private val scrobbleTracker: ScrobbleTracker,
    private val currentQueueSnapshotProvider: () -> PlaybackQueueSnapshot,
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
    fun onPlayerStoppedOrEnded(exo: Player?, endedNaturally: Boolean = false) {
        val reason = if (endedNaturally) ScrobbleEndReason.COMPLETED else ScrobbleEndReason.STOPPED
        endScrobbleTrack(exo?.let(::scrobblePosition), reason)
    }

    @MainThread
    fun onPlayerError(exo: Player?) {
        endScrobbleTrack(exo?.let(::scrobblePosition), ScrobbleEndReason.ERROR)
    }

    @MainThread
    fun onQueueReplaced(exo: Player?) {
        endScrobbleTrack(exo?.let(::scrobblePosition), ScrobbleEndReason.REPLACED)
    }

    @MainThread
    fun onManualSkip(exo: Player?) {
        endScrobbleTrack(exo?.let(::scrobblePosition), ScrobbleEndReason.SKIPPED)
    }

    /**
     * Settles scrobble accounting for [outgoingQueueItemId] right before crossfade promotion
     * detaches the outgoing player.
     */
    @MainThread
    fun settleOutgoingTrackBeforeHandoff(
        outgoingQueueItemId: String,
        outgoingFinalPositionMs: Long?,
        userSkip: Boolean = false,
    ) {
        if (scrobbleQueueItemId == outgoingQueueItemId) {
            val reason = if (userSkip) ScrobbleEndReason.SKIPPED else ScrobbleEndReason.COMPLETED
            endScrobbleTrack(outgoingFinalPositionMs, reason)
        }
    }

    @MainThread
    fun onQueueCleared(exo: Player?) {
        endScrobbleTrack(exo?.let(::scrobblePosition), ScrobbleEndReason.STOPPED)
    }

    @MainThread
    fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int = Player.DISCONTINUITY_REASON_SEEK,
    ) {
        val oldId = oldPosition.mediaItem?.mediaId
        val newId = newPosition.mediaItem?.mediaId
        if (oldId != null && oldId == scrobbleQueueItemId) {
            if (newId != oldId) {
                val endReason = when (reason) {
                    Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> ScrobbleEndReason.COMPLETED
                    Player.DISCONTINUITY_REASON_REMOVE -> ScrobbleEndReason.REPLACED
                    else -> ScrobbleEndReason.SKIPPED
                }
                endScrobbleTrack(oldPosition.positionMs, endReason)
            } else if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                // Single-track repeat wraps to the same mediaId; settle the completed round with its exact end position.
                endScrobbleTrack(oldPosition.positionMs, ScrobbleEndReason.COMPLETED)
            } else {
                scrobbleTracker.onPositionDiscontinuity(oldPosition.positionMs, newPosition.positionMs)
            }
        }
    }

    @MainThread
    fun onRepeatTransition() {
        // The discontinuity already sampled the end of the previous round.
        endScrobbleTrack(finalPositionMs = null, endReason = ScrobbleEndReason.COMPLETED)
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
        val snapshot = currentQueueSnapshotProvider()
        val item = snapshot.currentItem
        if (item == null ||
            !scrobbleTracker.shouldTrackSong(item.song) ||
            exo.currentMediaItem?.mediaId != item.queueItemId ||
            exo.playbackState == Player.STATE_IDLE ||
            exo.playbackState == Player.STATE_ENDED
        ) {
            val reason = if (exo.playbackState == Player.STATE_ENDED) {
                ScrobbleEndReason.COMPLETED
            } else {
                ScrobbleEndReason.STOPPED
            }
            endScrobbleTrack(scrobblePosition(exo), reason)
            return
        }
        if (scrobbleQueueItemId != item.queueItemId || !scrobbleTracker.hasActiveSessionFor(item.song)) {
            scrobbleTracker.onTrackSelected(
                song = item.song,
                sourceContext = resolveScrobbleSourceContext(item, snapshot.sourceContext),
                initialPositionMs = exo.currentPosition.coerceAtLeast(0L),
            )
            scrobbleQueueItemId = item.queueItemId.takeIf { scrobbleTracker.hasActiveSessionFor(item.song) }
        }
        if (scrobbleQueueItemId == null) return
        samplePlayback(exo, rebasePosition)
    }

    @MainThread
    fun onProgressTick(
        exo: Player,
        isInternalMutation: Boolean,
        song: Song?,
        minPollIntervalMs: Long,
    ): Long? {
        if (isInternalMutation) return null
        val currentItem = currentQueueSnapshotProvider().currentItem
        val needsResync = scrobblePosition(exo) == null ||
            currentItem == null ||
            currentItem.queueItemId != scrobbleQueueItemId ||
            !scrobbleTracker.hasActiveSessionFor(currentItem.song)
        if (needsResync) {
            syncPlayback(exo)
            if (scrobblePosition(exo) == null) return null
        } else {
            samplePlayback(exo)
        }
        val activeSong = song ?: currentItem?.song
        return if (activeSong != null && scrobbleTracker.shouldTrackSong(activeSong)) {
            scrobbleTracker.nextPollDelayMs(
                song = activeSong,
                resolvedDurationMs = resolveDurationMs(exo, activeSong),
                minPollIntervalMs = minPollIntervalMs,
            )
        } else {
            null
        }
    }

    private fun scrobblePosition(exo: Player): Long? {
        val trackedId = scrobbleQueueItemId ?: return null
        return exo.currentPosition.takeIf { exo.currentMediaItem?.mediaId == trackedId }
    }

    private fun endScrobbleTrack(
        finalPositionMs: Long? = null,
        endReason: ScrobbleEndReason? = null,
    ) {
        if (scrobbleQueueItemId != null) {
            scrobbleTracker.onTrackEnded(finalPositionMs, endReason)
            scrobbleQueueItemId = null
        }
    }

    private fun samplePlayback(exo: Player, rebasePosition: Boolean = false) {
        val item = currentQueueSnapshotProvider().currentItem ?: return
        if (exo.currentMediaItem?.mediaId != item.queueItemId) return
        val song = item.song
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

    companion object {
        /**
         * Resolves container attribution for [item] without misattributing priority queue inserts
         * (`UP_NEXT_PRIORITY`) or infinite-radio tracks (`AUTOPLAY`) to the originating container.
         */
        fun resolveScrobbleSourceContext(
            item: PlaybackQueueItem,
            queueSourceContext: QueueSourceContext?,
        ): ScrobbleSourceContext? = when (item.originSection) {
            QueueSection.UP_NEXT_PRIORITY -> null
            QueueSection.AUTOPLAY -> ScrobbleSourceContext(
                type = ScrobbleSourceType.RADIO,
                sourceId = null,
                title = null,
            )
            QueueSection.CONTINUATION,
            QueueSection.CURRENT,
            QueueSection.HISTORY,
            -> {
                if (queueSourceContext != null) {
                    ScrobbleSourceContext(
                        type = ScrobbleSourceType.fromQueueSourceType(queueSourceContext.type),
                        sourceId = queueSourceContext.sourceId?.trim()?.takeIf { it.isNotEmpty() },
                        title = queueSourceContext.title.trim().takeIf { it.isNotEmpty() },
                    )
                } else if (item.song.isPodcastEpisode) {
                    val meta = item.song.podcastEpisodeMeta
                    ScrobbleSourceContext(
                        type = ScrobbleSourceType.PODCAST,
                        sourceId = meta?.podcastId?.trim()?.takeIf { it.isNotEmpty() },
                        title = item.song.albumTitle?.trim()?.takeIf { it.isNotEmpty() },
                    )
                } else {
                    null
                }
            }
        }
    }
}
