package com.amplayer.navidrome.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView

internal const val DEFAULT_FALLBACK_REFRESH_RATE_HZ: Float = 60f
internal const val PREFERRED_HIGH_REFRESH_CEILING_HZ: Float = 120.5f

private const val HIGH_REFRESH_LOG_TAG: String = "HighRefreshRate"
private const val HIGH_REFRESH_MODE_TOLERANCE_HZ: Float = 0.5f

internal data class DisplayModeCandidate(
    val modeId: Int,
    val physicalWidth: Int,
    val physicalHeight: Int,
    val refreshRateHz: Float,
)

/**
 * Adaptive high refresh rate (90/120/144Hz / LTPO VRR) helper (`M7.6`):
 * - Selects the highest matching-resolution display mode within the active display ceiling
 *   (defaulting to `<= 120Hz` unless the display is already running above `120Hz`), avoiding
 *   `144Hz` mode mismatches on devices whose system peak refresh setting is capped at `120Hz`.
 * - Restores the resolved high refresh mode while foregrounded and releases the hint (`0f`) on
 *   `onStop` / background so LTPO panels save power off-screen.
 */
@Suppress("DEPRECATION")
internal fun Activity.requestHighestRefreshRateMode() {
    runCatching {
        val preferredMode = resolveHighestRefreshRateMode() ?: return
        val targetRate = resolveAdaptiveRefreshRateTarget(
            isActiveMotion = true,
            maxSupportedRefreshRateHz = preferredMode.refreshRate,
        )
        val lp = window.attributes
        if (lp.preferredDisplayModeId != preferredMode.modeId ||
            lp.preferredRefreshRate != targetRate
        ) {
            lp.preferredDisplayModeId = preferredMode.modeId
            lp.preferredRefreshRate = targetRate
            window.attributes = lp
        }
    }.onFailure { error ->
        Log.d(HIGH_REFRESH_LOG_TAG, "Failed to request highest refresh rate mode", error)
    }
}

/**
 * Hints the window compositor with the resolved high refresh rate (`>= 60Hz`) when active
 * in foreground vs. `0f` when stopped/backgrounded so LTPO panels can drop refresh rate off-screen.
 */
@Suppress("DEPRECATION")
internal fun Activity.updateAdaptiveRefreshRateHint(isActiveMotion: Boolean) {
    runCatching {
        val preferredMode = if (isActiveMotion) resolveHighestRefreshRateMode() else null
        val targetRate = resolveAdaptiveRefreshRateTarget(
            isActiveMotion = isActiveMotion,
            maxSupportedRefreshRateHz = preferredMode?.refreshRate,
        )
        val lp = window.attributes
        val modeNeedsUpdate = preferredMode != null && lp.preferredDisplayModeId != preferredMode.modeId
        val balanceNeedsUpdate = !isActiveMotion &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
            !lp.isFrameRatePowerSavingsBalanced
        if (modeNeedsUpdate || lp.preferredRefreshRate != targetRate || balanceNeedsUpdate) {
            if (preferredMode != null) {
                lp.preferredDisplayModeId = preferredMode.modeId
            }
            lp.preferredRefreshRate = targetRate
            if (!isActiveMotion && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                lp.isFrameRatePowerSavingsBalanced = true
            }
            window.attributes = lp
        }
    }.onFailure { error ->
        Log.d(HIGH_REFRESH_LOG_TAG, "Failed to update adaptive refresh rate hint", error)
    }
}

/**
 * Demand-driven high-refresh burst controller for smooth hands-off lyrics line transitions on
 * Android 14–17 VRR/LTPO panels (including OEM touch-idle governors such as ColorOS `TouchIdle`):
 * - While [setBurstActive] is `true`, emits explicit numeric Hz votes via public `View.setRequestedFrameRate`,
 *   `WindowManager.LayoutParams` (`preferredDisplayModeId`, `preferredRefreshRate`, and
 *   `isFrameRatePowerSavingsBalanced = false` on API 35+), and a lightweight child `SurfaceControl`
 *   frame-rate vote (`FRAME_RATE_COMPATIBILITY_FIXED_SOURCE` / `CHANGE_FRAME_RATE_ALWAYS`).
 * - Immediately clears all votes when settled, paused, or disposed so the display drops back to
 *   60Hz / idle power savings with zero persistent high-Hz lock.
 */
internal data class DisplayModeCacheKey(
    val displayId: Int,
    val currentModeId: Int,
    val physicalWidth: Int,
    val physicalHeight: Int,
    val supportedModeCount: Int,
)

@Stable
internal class HighRefreshBurstController(
    private val activity: Activity?,
    private val view: View,
    val targetHighRefreshRateHz: Float,
) {
    private var burstActive: Boolean = false
    private var voterSurfaceControl: SurfaceControl? = null
    private var voterAttached: Boolean = false
    private var cachedDisplayModeKey: DisplayModeCacheKey? = null
    private var cachedPreferredDisplayModeId: Int? = null

    fun setBurstActive(active: Boolean) {
        if (burstActive == active) return
        burstActive = active
        val targetHz = targetHighRefreshRateHz.takeIf { it.isFinite() && it >= DEFAULT_FALLBACK_REFRESH_RATE_HZ }
            ?: DEFAULT_FALLBACK_REFRESH_RATE_HZ

        applyViewFrameRateVote(active = active, targetHz = targetHz)
        applyWindowBurstHint(active = active, targetHz = targetHz)
        applySurfaceControlFrameRateVote(active = active, targetHz = targetHz)
    }

    fun release() {
        if (burstActive) {
            setBurstActive(false)
        }
        cachedDisplayModeKey = null
        cachedPreferredDisplayModeId = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val sc = voterSurfaceControl
            voterSurfaceControl = null
            voterAttached = false
            if (sc != null) {
                runCatching {
                    SurfaceControl.Transaction()
                        .reparent(sc, null)
                        .apply()
                    sc.release()
                }.onFailure { error ->
                    Log.d(HIGH_REFRESH_LOG_TAG, "Failed to release frame-rate voter SurfaceControl", error)
                }
            }
        }
    }

    private fun applyViewFrameRateVote(active: Boolean, targetHz: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        val requested = if (active) targetHz else View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
        runCatching {
            view.setRequestedFrameRate(requested)
            activity?.window?.decorView?.setRequestedFrameRate(requested)
        }.onFailure { error ->
            Log.d(HIGH_REFRESH_LOG_TAG, "Failed to apply View.setRequestedFrameRate($requested)", error)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveCachedPreferredModeId(hostActivity: Activity): Int? {
        val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            hostActivity.display
        } else {
            hostActivity.windowManager.defaultDisplay
        } ?: return null

        val currentMode = activeDisplay.mode
        val supportedModes = activeDisplay.supportedModes
        val key = DisplayModeCacheKey(
            displayId = activeDisplay.displayId,
            currentModeId = currentMode.modeId,
            physicalWidth = currentMode.physicalWidth,
            physicalHeight = currentMode.physicalHeight,
            supportedModeCount = supportedModes.size,
        )
        val existingId = cachedPreferredDisplayModeId
        if (cachedDisplayModeKey == key && existingId != null) {
            return existingId
        }
        val candidates = supportedModes.map { mode ->
            DisplayModeCandidate(
                modeId = mode.modeId,
                physicalWidth = mode.physicalWidth,
                physicalHeight = mode.physicalHeight,
                refreshRateHz = mode.refreshRate,
            )
        }
        val currentCandidate = DisplayModeCandidate(
            modeId = currentMode.modeId,
            physicalWidth = currentMode.physicalWidth,
            physicalHeight = currentMode.physicalHeight,
            refreshRateHz = currentMode.refreshRate,
        )
        val resolvedModeId = resolvePreferredHighRefreshMode(
            candidates = candidates,
            currentMode = currentCandidate,
        )?.modeId ?: currentMode.modeId
        cachedDisplayModeKey = key
        cachedPreferredDisplayModeId = resolvedModeId
        return resolvedModeId
    }

    @Suppress("DEPRECATION")
    private fun applyWindowBurstHint(active: Boolean, targetHz: Float) {
        val hostActivity = activity ?: return
        runCatching {
            val window = hostActivity.window ?: return
            val lp = window.attributes
            var changed = false
            if (active) {
                val preferredModeId = resolveCachedPreferredModeId(hostActivity)
                if (preferredModeId != null && lp.preferredDisplayModeId != preferredModeId) {
                    lp.preferredDisplayModeId = preferredModeId
                    changed = true
                }
                if (lp.preferredRefreshRate != targetHz) {
                    lp.preferredRefreshRate = targetHz
                    changed = true
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                    lp.isFrameRatePowerSavingsBalanced
                ) {
                    lp.isFrameRatePowerSavingsBalanced = false
                    changed = true
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                !lp.isFrameRatePowerSavingsBalanced
            ) {
                lp.isFrameRatePowerSavingsBalanced = true
                changed = true
            }
            if (changed) {
                window.attributes = lp
            }
        }.onFailure { error ->
            Log.d(HIGH_REFRESH_LOG_TAG, "Failed to apply window high-refresh burst hint", error)
        }
    }

    private fun applySurfaceControlFrameRateVote(active: Boolean, targetHz: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runCatching {
            if (!active) {
                val existing = voterSurfaceControl ?: return
                val tx = SurfaceControl.Transaction()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    tx.clearFrameRate(existing)
                } else {
                    tx.setFrameRate(
                        existing,
                        0f,
                        Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
                    )
                }
                tx.setVisibility(existing, false)
                tx.apply()
                return
            }

            val rootSurfaceControl = view.rootSurfaceControl ?: return
            val sc = voterSurfaceControl ?: SurfaceControl.Builder()
                .setName("WeiloXHighRefreshBurst")
                .setHidden(false)
                .build()
                .also { voterSurfaceControl = it }

            val tx = if (!voterAttached) {
                rootSurfaceControl.buildReparentTransaction(sc)?.also {
                    voterAttached = true
                } ?: SurfaceControl.Transaction()
            } else {
                SurfaceControl.Transaction()
            }
            tx.setVisibility(sc, true)
            tx.setFrameRate(
                sc,
                targetHz,
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                Surface.CHANGE_FRAME_RATE_ALWAYS,
            )
            tx.apply()
        }.onFailure { error ->
            Log.d(HIGH_REFRESH_LOG_TAG, "Failed to apply SurfaceControl frame-rate vote", error)
        }
    }
}

@Composable
internal fun rememberHighRefreshBurstController(): HighRefreshBurstController {
    val context = LocalContext.current
    val view = LocalView.current
    val activity = remember(context) { context.findHostActivity() }
    val targetHz = remember(activity, view) {
        val modeHz = activity?.resolveHighestRefreshRateMode()?.refreshRate
            ?: runCatching { view.display?.refreshRate }.getOrNull()
        resolveAdaptiveRefreshRateTarget(
            isActiveMotion = true,
            maxSupportedRefreshRateHz = modeHz?.coerceAtMost(PREFERRED_HIGH_REFRESH_CEILING_HZ),
        )
    }
    val controller = remember(activity, view, targetHz) {
        HighRefreshBurstController(
            activity = activity,
            view = view,
            targetHighRefreshRateHz = targetHz,
        )
    }
    DisposableEffect(controller) {
        onDispose { controller.release() }
    }
    return controller
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

@Suppress("DEPRECATION")
internal fun Activity.resolveHighestRefreshRateMode(): Display.Mode? {
    val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        display
    } else {
        windowManager.defaultDisplay
    } ?: return null

    val currentMode = activeDisplay.mode
    val candidates = activeDisplay.supportedModes.map { mode ->
        DisplayModeCandidate(
            modeId = mode.modeId,
            physicalWidth = mode.physicalWidth,
            physicalHeight = mode.physicalHeight,
            refreshRateHz = mode.refreshRate,
        )
    }
    val currentCandidate = DisplayModeCandidate(
        modeId = currentMode.modeId,
        physicalWidth = currentMode.physicalWidth,
        physicalHeight = currentMode.physicalHeight,
        refreshRateHz = currentMode.refreshRate,
    )
    val chosen = resolvePreferredHighRefreshMode(
        candidates = candidates,
        currentMode = currentCandidate,
    )
    return chosen?.let { target ->
        activeDisplay.supportedModes.firstOrNull { it.modeId == target.modeId }
    } ?: currentMode
}

/**
 * Pure display-mode selector: picks the highest matching-resolution refresh mode within the
 * effective ceiling (`max(preferredCeilingHz, currentMode.refreshRateHz)`). This selects `120Hz`
 * rather than `144Hz` when a 144Hz-capable display is running at a `<= 120Hz` system peak cap,
 * while still honoring `144Hz` if the user explicitly enabled 144Hz mode.
 */
internal fun resolvePreferredHighRefreshMode(
    candidates: List<DisplayModeCandidate>,
    currentMode: DisplayModeCandidate,
    preferredCeilingHz: Float = PREFERRED_HIGH_REFRESH_CEILING_HZ,
): DisplayModeCandidate? {
    val sameResolution = candidates.filter { mode ->
        mode.physicalWidth == currentMode.physicalWidth &&
            mode.physicalHeight == currentMode.physicalHeight &&
            mode.refreshRateHz.isFinite() &&
            mode.refreshRateHz > 0f
    }
    if (sameResolution.isEmpty()) return currentMode

    val currentHz = currentMode.refreshRateHz.takeIf { it.isFinite() && it > 0f } ?: DEFAULT_FALLBACK_REFRESH_RATE_HZ
    val safeCeiling = preferredCeilingHz.takeIf { it.isFinite() && it >= DEFAULT_FALLBACK_REFRESH_RATE_HZ }
        ?: PREFERRED_HIGH_REFRESH_CEILING_HZ
    val effectiveCeiling = maxOf(safeCeiling, currentHz)

    return sameResolution
        .filter { it.refreshRateHz <= effectiveCeiling + HIGH_REFRESH_MODE_TOLERANCE_HZ }
        .maxByOrNull { it.refreshRateHz }
        ?: sameResolution.maxByOrNull { it.refreshRateHz }
        ?: currentMode
}

/**
 * Pure refresh-rate target resolver: returns `0f` when backgrounded/inactive and clamps the
 * device's resolved max refresh rate to `>= 60f` when active.
 */
internal fun resolveAdaptiveRefreshRateTarget(
    isActiveMotion: Boolean,
    maxSupportedRefreshRateHz: Float?,
): Float {
    if (!isActiveMotion) return 0f
    val candidate = maxSupportedRefreshRateHz ?: DEFAULT_FALLBACK_REFRESH_RATE_HZ
    return if (candidate.isFinite() && candidate >= DEFAULT_FALLBACK_REFRESH_RATE_HZ) {
        candidate
    } else {
        DEFAULT_FALLBACK_REFRESH_RATE_HZ
    }
}
