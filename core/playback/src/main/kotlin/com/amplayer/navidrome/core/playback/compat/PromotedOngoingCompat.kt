package com.amplayer.navidrome.core.playback.compat

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Bundle

/**
 * Forward-compatibility helper for Android 16 (API 36) Promoted Ongoing / Live Updates
 * notifications and OPPO ColorOS lockscreen / AOD media capsule hints (M6.14).
 *
 * Gracefully degrades to no-ops on Android 10–15 without requiring privileged permissions.
 */
object PromotedOngoingCompat {

    const val ANDROID_16_API_LEVEL: Int = 36
    const val EXTRA_REQUEST_PROMOTED_ONGOING: String = "android.requestPromotedOngoing"
    const val EXTRA_COLOROS_MEDIA_CAPSULE: String = "oplus.media.capsule.enabled"

    /**
     * Checks whether the current OS supports Android 16 promoted ongoing notifications
     * and grants the app permission to post them.
     */
    fun canPostPromotedNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < ANDROID_16_API_LEVEL) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching {
            val method = NotificationManager::class.java.getMethod("canPostPromotedNotifications")
            (method.invoke(nm) as? Boolean) == true
        }.getOrDefault(false)
    }

    /**
     * Attaches Android 16 Live Updates promoted-ongoing hint and ColorOS capsule extras
     * to a notification extras [Bundle] when appropriate.
     */
    fun applyPromotedExtras(
        extras: Bundle,
        requestPromoted: Boolean = true,
    ): Bundle {
        if (requestPromoted && Build.VERSION.SDK_INT >= ANDROID_16_API_LEVEL) {
            extras.putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
        }
        extras.putBoolean(EXTRA_COLOROS_MEDIA_CAPSULE, true)
        return extras
    }

    /**
     * Applies Android 16 promoted ongoing flag onto an existing [Notification.Builder] safely.
     */
    fun applyToBuilder(
        builder: Notification.Builder,
        context: Context,
    ): Notification.Builder {
        val extras = Bundle()
        applyPromotedExtras(
            extras = extras,
            requestPromoted = canPostPromotedNotifications(context),
        )
        builder.addExtras(extras)
        return builder
    }
}
