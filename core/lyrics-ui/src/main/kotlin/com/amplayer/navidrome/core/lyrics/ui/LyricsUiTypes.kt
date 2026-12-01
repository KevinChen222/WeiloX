package com.amplayer.navidrome.core.lyrics.ui

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalContext
import kotlin.coroutines.CoroutineContext

/**
 * Lambda provider supplying current playback position in milliseconds.
 *
 * Read exclusively inside `DrawScope` or throttled line-boundary trackers so millisecond progress
 * updates never trigger Compose tree recompositions.
 */
typealias PositionProvider = () -> Long

/**
 * Observes system `ANIMATOR_DURATION_SCALE` and coroutine [MotionDurationScale] without executing
 * synchronous `Settings.Global` Binder IPC on every animation frame.
 */
@Composable
internal fun rememberAnimationsDisabledState(): State<Boolean> {
    val context = LocalContext.current
    val systemDisabledState = remember(context) {
        mutableStateOf(readSystemAnimatorScaleDisabled(context))
    }
    val motionDisabledState = remember { mutableStateOf(false) }
    val combinedState = remember {
        mutableStateOf(systemDisabledState.value || motionDisabledState.value)
    }

    DisposableEffect(context) {
        val resolver = context.contentResolver
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                val sysDisabled = readSystemAnimatorScaleDisabled(context)
                systemDisabledState.value = sysDisabled
                combinedState.value = sysDisabled || motionDisabledState.value
            }
        }
        val registered = runCatching {
            resolver.registerContentObserver(uri, false, observer)
            true
        }.getOrDefault(false)
        onDispose {
            if (registered) {
                runCatching { resolver.unregisterContentObserver(observer) }
            }
        }
    }

    LaunchedEffect(context) {
        val motionScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        val motionDisabled = motionScale <= 0f
        motionDisabledState.value = motionDisabled
        combinedState.value = systemDisabledState.value || motionDisabled
    }

    return combinedState
}

internal fun readSystemAnimatorScaleDisabled(context: Context): Boolean {
    val systemScale = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
    }.getOrDefault(1f)
    return systemScale <= 0f
}

/**
 * One-shot check whether system accessibility ("Remove animations") or test harness animation
 * scale is 0. Prefer [rememberAnimationsDisabledState] inside composables so animation loops
 * never perform per-frame Binder IPC.
 */
internal fun areAnimationsDisabled(
    coroutineContext: CoroutineContext,
    context: Context,
): Boolean {
    val motionScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    if (motionScale <= 0f) return true
    return readSystemAnimatorScaleDisabled(context)
}

/**
 * Formats milliseconds into `m:ss` (e.g. `1:42`) for timeline jump capsules.
 */
internal fun formatLyricsTimestamp(timeMs: Long): String {
    val totalSeconds = (timeMs.coerceAtLeast(0L) / 1_000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}
