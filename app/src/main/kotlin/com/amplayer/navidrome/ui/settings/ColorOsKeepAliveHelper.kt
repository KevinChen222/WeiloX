package com.amplayer.navidrome.ui.settings

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * OPPO ColorOS / OnePlus OxygenOS / Realme UI background playback keep-alive & battery whitelist
 * launcher (`M6.14`), with graceful fallback to standard Android Battery Optimization settings.
 */
object ColorOsKeepAliveHelper {

    fun isColorOsOrOplus(): Boolean {
        val brand = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        return "oppo" in brand || "oneplus" in brand || "realme" in brand
    }

    /**
     * Attempts to launch ColorOS battery / auto-startup management; falls back cleanly to standard
     * Android `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` or App Details so it never crashes.
     */
    fun openBatteryKeepAliveSettings(context: Context): Boolean {
        val candidates = buildList {
            if (isColorOsOrOplus()) {
                add(
                    Intent().setComponent(
                        ComponentName(
                            "com.oplus.battery",
                            "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity",
                        ),
                    ),
                )
                add(
                    Intent().setComponent(
                        ComponentName(
                            "com.coloros.safecenter",
                            "com.coloros.safecenter.startupapp.StartupAppListActivity",
                        ),
                    ),
                )
            }
            add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            add(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null),
                ),
            )
        }

        for (intent in candidates) {
            val launched = runCatching {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (launched) return true
        }
        return false
    }
}
