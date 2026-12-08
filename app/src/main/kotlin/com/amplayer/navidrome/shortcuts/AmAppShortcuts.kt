package com.amplayer.navidrome.shortcuts

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.amplayer.navidrome.MainActivity
import com.amplayer.navidrome.R

/**
 * Static + dynamic App Shortcuts contract (`M6.10`):
 * - Resume last playback
 * - Shuffle favorites
 * - Jump directly to Search tab
 */
object AmAppShortcuts {
    const val ACTION_RESUME = "com.amplayer.navidrome.ACTION_SHORTCUT_RESUME"
    const val ACTION_SHUFFLE_FAVORITES = "com.amplayer.navidrome.ACTION_SHORTCUT_SHUFFLE_FAVORITES"
    const val ACTION_SEARCH = "com.amplayer.navidrome.ACTION_SHORTCUT_SEARCH"

    fun publishDynamicShortcuts(
        context: Context,
        lastTrackTitle: String? = null,
    ) {
        runCatching {
            val resumeLabel = if (!lastTrackTitle.isNullOrBlank()) {
                "继续：$lastTrackTitle".take(24)
            } else {
                "继续上次播放"
            }
            val icon = IconCompat.createWithResource(context, android.R.drawable.ic_media_play)
            val shortcuts = listOf(
                ShortcutInfoCompat.Builder(context, "dyn_resume")
                    .setShortLabel(resumeLabel)
                    .setLongLabel(resumeLabel)
                    .setIcon(icon)
                    .setIntent(
                        Intent(context, MainActivity::class.java).apply {
                            action = ACTION_RESUME
                        },
                    )
                    .build(),
                ShortcutInfoCompat.Builder(context, "dyn_shuffle_favorites")
                    .setShortLabel(context.getString(R.string.shortcut_shuffle_fav_short))
                    .setLongLabel(context.getString(R.string.shortcut_shuffle_fav_long))
                    .setIcon(icon)
                    .setIntent(
                        Intent(context, MainActivity::class.java).apply {
                            action = ACTION_SHUFFLE_FAVORITES
                        },
                    )
                    .build(),
                ShortcutInfoCompat.Builder(context, "dyn_search")
                    .setShortLabel("搜索曲库")
                    .setLongLabel("打开曲库搜索")
                    .setIcon(icon)
                    .setIntent(
                        Intent(context, MainActivity::class.java).apply {
                            action = ACTION_SEARCH
                        },
                    )
                    .build(),
            )
            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        }
    }
}
