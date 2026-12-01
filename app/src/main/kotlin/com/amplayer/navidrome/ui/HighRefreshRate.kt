package com.amplayer.navidrome.ui

import android.app.Activity
import android.os.Build
import android.view.Display

internal const val DEFAULT_FALLBACK_REFRESH_RATE_HZ: Float = 60f

/**
 * Adaptive high refresh rate (90/120/144Hz / LTPO ARR) helper (`M7.6`):
 * - Locks both `preferredDisplayModeId` and `preferredRefreshRate` to the highest refresh rate
 *   display mode matching the current physical resolution so Android 14/15 LTPO panels and OEM
 *   ROMs (ColorOS / OxygenOS / HyperOS / OneUI) do not throttle UI animations back to 60Hz.
 * - Restores the device's actual max refresh rate (`>= 60Hz`) while foregrounded and releases
 *   the hint (`0f`) only on `onStop` / background so LTPO panels save power when idle.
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
    }
}

/**
 * Hints the window compositor with the device's actual max refresh rate (`>= 60Hz`) when active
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
        if (modeNeedsUpdate || lp.preferredRefreshRate != targetRate) {
            if (preferredMode != null) {
                lp.preferredDisplayModeId = preferredMode.modeId
            }
            lp.preferredRefreshRate = targetRate
            window.attributes = lp
        }
    }
}

@Suppress("DEPRECATION")
private fun Activity.resolveHighestRefreshRateMode(): Display.Mode? {
    val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        display
    } else {
        windowManager.defaultDisplay
    } ?: return null

    val currentMode = activeDisplay.mode
    return activeDisplay.supportedModes
        .filter { mode ->
            mode.physicalWidth == currentMode.physicalWidth &&
                mode.physicalHeight == currentMode.physicalHeight
        }
        .maxByOrNull { it.refreshRate }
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
