package com.amplayer.navidrome.core.playback.dsp

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Injectable FIFO barrier ensuring previously enqueued `setVolume(0f)` and `play()` commands
 * have been processed by ExoPlayer's playback looper before starting a fade-in ramp.
 */
internal fun interface PlayPausePlaybackLooperBarrier {
    suspend fun await(player: Player)
}

/**
 * Awaits both the ExoPlayer playback-looper FIFO barrier and [advancingSignal] within [timeoutMs].
 * Returns `true` when both completed before timeout, or `false` on bounded fallback timeout.
 */
internal suspend fun awaitPlayPauseAudioStartReady(
    player: Player,
    barrier: PlayPausePlaybackLooperBarrier,
    advancingSignal: CompletableDeferred<Unit>,
    timeoutMs: Long,
): Boolean {
    val completed = withTimeoutOrNull(timeoutMs) {
        barrier.await(player)
        advancingSignal.await()
        true
    }
    return completed == true
}

/**
 * Production FIFO barrier backed by [ExoPlayer.createMessage] targeting [ExoPlayer.getPlaybackLooper].
 */
@OptIn(UnstableApi::class)
internal object ExoPlayerPlaybackLooperBarrier : PlayPausePlaybackLooperBarrier {

    override suspend fun await(player: Player) {
        val exo = player as? ExoPlayer ?: return
        val looper = readPlaybackLooper(exo) ?: return
        if (!isLooperThreadAlive(looper)) return
        suspendCancellableCoroutine { cont ->
            val resumed = AtomicBoolean(false)
            val resumeOnce = {
                if (resumed.compareAndSet(false, true) && cont.isActive) cont.resume(Unit)
            }
            val message = createBarrierMessage(exo, looper, resumeOnce)
            if (message == null) {
                resumeOnce()
                return@suspendCancellableCoroutine
            }
            cont.invokeOnCancellation { cancelBarrierMessage(message) }
            if (!sendBarrierMessage(message)) resumeOnce()
        }
    }

    private fun readPlaybackLooper(exo: ExoPlayer): Looper? = try {
        exo.playbackLooper
    } catch (_: RuntimeException) {
        null
    }

    private fun isLooperThreadAlive(looper: Looper): Boolean = try {
        val thread: Thread? = looper.thread
        thread?.isAlive == true
    } catch (_: RuntimeException) {
        false
    }

    private fun createBarrierMessage(
        exo: ExoPlayer,
        looper: Looper,
        onReached: () -> Unit,
    ): PlayerMessage? = try {
        val message: PlayerMessage? = exo.createMessage { _, _ -> onReached() }
        message?.setLooper(looper)
    } catch (_: RuntimeException) {
        null
    }

    private fun sendBarrierMessage(message: PlayerMessage): Boolean = try {
        message.send()
        true
    } catch (_: RuntimeException) {
        false
    }

    private fun cancelBarrierMessage(message: PlayerMessage) {
        try {
            message.cancel()
        } catch (_: RuntimeException) {
            // Player may already be released.
        }
    }
}
