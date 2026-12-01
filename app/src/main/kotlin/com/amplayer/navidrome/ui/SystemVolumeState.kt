package com.amplayer.navidrome.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.roundToInt

private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"

@Stable
class SystemVolumeController(
    private val audioManager: AudioManager?,
) {
    private val _volumeFraction = mutableFloatStateOf(readSystemVolumeFraction())

    val volumeFraction: Float
        get() = _volumeFraction.floatValue

    fun refreshFromSystem() {
        _volumeFraction.floatValue = readSystemVolumeFraction()
    }

    fun setVolumeFraction(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        _volumeFraction.floatValue = clamped
        val mgr = audioManager ?: return
        val maxVol = mgr.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val minVol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            mgr.getStreamMinVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(0)
        } else {
            0
        }
        val target = (minVol + clamped * (maxVol - minVol)).roundToInt().coerceIn(minVol, maxVol)
        runCatching {
            mgr.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        }
    }

    private fun readSystemVolumeFraction(): Float {
        val mgr = audioManager ?: return 0.5f
        val maxVol = mgr.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val minVol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            mgr.getStreamMinVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(0)
        } else {
            0
        }
        val current = mgr.getStreamVolume(AudioManager.STREAM_MUSIC)
        val span = (maxVol - minVol).coerceAtLeast(1)
        return ((current - minVol).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }
}

/**
 * Bidirectionally syncs the Now Playing volume slider with [AudioManager.STREAM_MUSIC] and
 * physical hardware volume keys while the Activity is in [Lifecycle.State.STARTED].
 */
@Composable
fun rememberSystemVolumeController(): SystemVolumeController {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val controller = remember(audioManager) { SystemVolumeController(audioManager) }

    DisposableEffect(context, lifecycleOwner, controller) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == ACTION_VOLUME_CHANGED) {
                    controller.refreshFromSystem()
                }
            }
        }
        var registered = false

        fun register() {
            if (!registered) {
                runCatching {
                    val filter = IntentFilter(ACTION_VOLUME_CHANGED)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                    } else {
                        @Suppress("DEPRECATION")
                        context.registerReceiver(receiver, filter)
                    }
                    registered = true
                }
            }
        }

        fun unregister() {
            if (registered) {
                runCatching { context.unregisterReceiver(receiver) }
                registered = false
            }
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    controller.refreshFromSystem()
                    register()
                }
                Lifecycle.Event.ON_STOP -> unregister()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            controller.refreshFromSystem()
            register()
        }

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            unregister()
        }
    }

    return controller
}
