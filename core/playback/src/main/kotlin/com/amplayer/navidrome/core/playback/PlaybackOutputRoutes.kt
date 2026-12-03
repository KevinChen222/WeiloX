package com.amplayer.navidrome.core.playback

import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import java.lang.ref.WeakReference
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

data class PlaybackOutputDevice(val type: Int, val productName: String?)

/** The primary AudioTrack owns the route. Recording outputs are never candidates. */
object PlaybackOutputRoutes {
    private val primary = MutableStateFlow<WeakReference<AudioTrack>?>(null)

    @UnstableApi
    internal fun onOutputCreated(output: AudioOutput) {
        primary.value = (output as? AudioTrackAudioOutput)?.audioTrack?.let(::WeakReference)
    }

    /** Only attach a system listener while the signal path is being observed. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val devices: Flow<PlaybackOutputDevice?> = primary.flatMapLatest { reference ->
        val track = reference?.get()
        if (track == null || track.state != AudioTrack.STATE_INITIALIZED) return@flatMapLatest flowOf<PlaybackOutputDevice?>(null)
        callbackFlow<PlaybackOutputDevice?> {
            fun publishRoute() {
                val device = track.routedDevice
                trySend(device?.let { PlaybackOutputDevice(it.type, it.productName?.toString()?.takeIf(String::isNotBlank)) })
            }
            val listener = AudioRouting.OnRoutingChangedListener { publishRoute() }
            track.addOnRoutingChangedListener(listener, Handler(Looper.getMainLooper()))
            publishRoute()
            awaitClose { track.removeOnRoutingChangedListener(listener) }
        }
    }.distinctUntilChanged()
}
