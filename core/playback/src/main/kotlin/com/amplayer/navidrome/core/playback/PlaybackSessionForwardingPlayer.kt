package com.amplayer.navidrome.core.playback

import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Thin [ForwardingPlayer] wrapper supplied to [androidx.media3.session.MediaLibrarySession] so
 * notification, lockscreen, Bluetooth AVRCP, Android Auto, and headset Play/Pause commands route
 * through [PlaybackEngine] and [com.amplayer.navidrome.core.playback.dsp.PlayPauseFadeController]
 * identically to in-app controls.
 */
@UnstableApi
internal class PlaybackSessionForwardingPlayer(
    player: Player,
    private val onPlayRequested: () -> Unit,
    private val onPauseRequested: () -> Unit,
    private val effectivePlayingOverride: () -> Boolean? = { null },
) : ForwardingPlayer(player) {

    private val registeredListeners = CopyOnWriteArrayList<Player.Listener>()

    override fun play() {
        onPlayRequested()
    }

    override fun pause() {
        onPauseRequested()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) {
            onPlayRequested()
        } else {
            onPauseRequested()
        }
    }

    override fun getPlayWhenReady(): Boolean = when (effectivePlayingOverride()) {
        false -> false
        true -> true
        null -> super.getPlayWhenReady()
    }

    override fun isPlaying(): Boolean = when (effectivePlayingOverride()) {
        false -> false
        true -> super.isPlaying()
        null -> super.isPlaying()
    }

    override fun addListener(listener: Player.Listener) {
        registeredListeners.addIfAbsent(listener)
        super.addListener(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        registeredListeners.remove(listener)
        super.removeListener(listener)
    }

    /**
     * Pushes immediate Play/Pause intent changes (e.g. entering or reversing a pause fade-out) to
     * [androidx.media3.session.MediaLibrarySession] so notification and lockscreen controls update
     * immediately on tap without waiting for the fade-out tail to finish.
     */
    fun notifyEffectivePlaybackIntentChanged() {
        val playing = isPlaying
        val pwr = playWhenReady
        val events = runCatching {
            Player.Events(
                FlagSet.Builder()
                    .addAll(
                        Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED,
                    )
                    .build(),
            )
        }.getOrNull()
        for (listener in registeredListeners) {
            listener.onPlayWhenReadyChanged(pwr, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            listener.onIsPlayingChanged(playing)
            if (events != null) listener.onEvents(this, events)
        }
    }
}
