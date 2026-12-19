package com.amplayer.navidrome.core.designsystem.theme

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Process-scoped, reference-counted observers for `Settings.Global.ANIMATOR_DURATION_SCALE` and
 * `PowerManager.isPowerSaveMode`.
 *
 * Eliminates synchronous `Settings.Global` / `PowerManager` Binder IPC on Frame 0 of play/pause
 * and MiniPlayer expand transitions and avoids per-instance `ContentObserver` churn across list
 * equalizer bars while cleaning up automatically when all UI consumers leave composition.
 */
internal object SystemMotionAndPowerMonitor {
    private var scaleSubscribers = 0
    private var scaleAppContext: Context? = null
    private var scaleObserver: ContentObserver? = null
    private val animatorScaleState = mutableFloatStateOf(1f)

    private var powerSubscribers = 0
    private var powerAppContext: Context? = null
    private var powerReceiver: BroadcastReceiver? = null
    private val powerSaveState = mutableStateOf(false)

    fun currentAnimatorScaleState(context: Context): State<Float> {
        if (scaleSubscribers == 0) {
            val queried = queryAnimatorScale(context)
            if (animatorScaleState.floatValue != queried) {
                animatorScaleState.floatValue = queried
            }
        }
        return animatorScaleState
    }

    fun acquireAnimatorScale(context: Context) {
        val appCtx = context.applicationContext ?: context
        if (scaleSubscribers == 0) {
            scaleAppContext = appCtx
            val queried = queryAnimatorScale(appCtx)
            if (animatorScaleState.floatValue != queried) {
                animatorScaleState.floatValue = queried
            }
            val uri = runCatching {
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
            }.getOrNull()
            if (uri != null) {
                val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        val updated = queryAnimatorScale(appCtx)
                        if (animatorScaleState.floatValue != updated) {
                            animatorScaleState.floatValue = updated
                        }
                    }
                }
                if (runCatching {
                        appCtx.contentResolver.registerContentObserver(uri, false, observer)
                    }.isSuccess
                ) {
                    scaleObserver = observer
                }
            }
        }
        scaleSubscribers++
    }

    fun releaseAnimatorScale() {
        if (scaleSubscribers <= 0) return
        scaleSubscribers--
        if (scaleSubscribers == 0) {
            val obs = scaleObserver
            val ctx = scaleAppContext
            scaleObserver = null
            scaleAppContext = null
            if (obs != null && ctx != null) {
                runCatching { ctx.contentResolver.unregisterContentObserver(obs) }
            }
        }
    }

    fun currentPowerSaveState(context: Context): State<Boolean> {
        if (powerSubscribers == 0) {
            val queried = queryPowerSaveMode(context)
            if (powerSaveState.value != queried) {
                powerSaveState.value = queried
            }
        }
        return powerSaveState
    }

    fun acquirePowerSave(context: Context) {
        val appCtx = context.applicationContext ?: context
        if (powerSubscribers == 0) {
            powerAppContext = appCtx
            val queried = queryPowerSaveMode(appCtx)
            if (powerSaveState.value != queried) {
                powerSaveState.value = queried
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val updated = queryPowerSaveMode(appCtx)
                    if (powerSaveState.value != updated) {
                        powerSaveState.value = updated
                    }
                }
            }
            val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            val registered = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    appCtx.registerReceiver(receiver, filter)
                }
            }.isSuccess
            if (registered) {
                powerReceiver = receiver
            }
        }
        powerSubscribers++
    }

    fun releasePowerSave() {
        if (powerSubscribers <= 0) return
        powerSubscribers--
        if (powerSubscribers == 0) {
            val rec = powerReceiver
            val ctx = powerAppContext
            powerReceiver = null
            powerAppContext = null
            if (rec != null && ctx != null) {
                runCatching { ctx.unregisterReceiver(rec) }
            }
        }
    }

    private fun queryAnimatorScale(context: Context): Float = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
    }.getOrDefault(1f)

    private fun queryPowerSaveMode(context: Context): Boolean = runCatching {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isPowerSaveMode == true
    }.getOrDefault(false)
}

@Composable
internal fun rememberSystemAnimatorScaleState(
    context: Context = LocalContext.current,
): State<Float> {
    val appCtx = context.applicationContext ?: context
    val state = remember(appCtx) {
        SystemMotionAndPowerMonitor.currentAnimatorScaleState(appCtx)
    }
    DisposableEffect(appCtx) {
        SystemMotionAndPowerMonitor.acquireAnimatorScale(appCtx)
        onDispose {
            SystemMotionAndPowerMonitor.releaseAnimatorScale()
        }
    }
    return state
}

@Composable
internal fun rememberPowerSaveModeState(
    context: Context = LocalContext.current,
): State<Boolean> {
    val appCtx = context.applicationContext ?: context
    val state = remember(appCtx) {
        SystemMotionAndPowerMonitor.currentPowerSaveState(appCtx)
    }
    DisposableEffect(appCtx) {
        SystemMotionAndPowerMonitor.acquirePowerSave(appCtx)
        onDispose {
            SystemMotionAndPowerMonitor.releasePowerSave()
        }
    }
    return state
}
