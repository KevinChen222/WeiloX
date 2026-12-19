package com.amplayer.navidrome.shortcuts

import android.content.Context
import android.content.Intent
import androidx.annotation.VisibleForTesting
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.amplayer.navidrome.MainActivity
import com.amplayer.navidrome.R

internal data class PublishedShortcutsKey(
    val localeTags: String,
    val normalizedTrackTitle: String?,
)

internal fun shouldSkipDynamicShortcutsPublish(
    previousKey: PublishedShortcutsKey?,
    candidateKey: PublishedShortcutsKey,
    hasExplicitStringContext: Boolean,
): Boolean = !hasExplicitStringContext && previousKey == candidateKey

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

    @Volatile
    private var lastPublishedKey: PublishedShortcutsKey? = null

    @VisibleForTesting
    internal fun resetCacheForTest() {
        lastPublishedKey = null
    }

    fun publishDynamicShortcuts(
        context: Context,
        lastTrackTitle: String? = null,
        stringContext: Context = context,
    ) {
        runCatching {
            val normalizedTitle = lastTrackTitle?.trim()?.takeIf { it.isNotEmpty() }
            val localeTags = runCatching {
                stringContext.resources?.configuration?.locales?.toLanguageTags().orEmpty()
            }.getOrDefault("")
            val candidateKey = PublishedShortcutsKey(
                localeTags = localeTags,
                normalizedTrackTitle = normalizedTitle,
            )
            val hasExplicitStringContext = stringContext !== context
            if (shouldSkipDynamicShortcutsPublish(
                    previousKey = lastPublishedKey,
                    candidateKey = candidateKey,
                    hasExplicitStringContext = hasExplicitStringContext,
                )
            ) {
                return
            }

            val resumeShortLabel = if (!lastTrackTitle.isNullOrBlank()) {
                stringContext.getString(R.string.shortcut_resume_with_title, lastTrackTitle).take(24)
            } else {
                stringContext.getString(R.string.shortcut_resume_short)
            }
            val resumeLongLabel = if (!lastTrackTitle.isNullOrBlank()) {
                stringContext.getString(R.string.shortcut_resume_with_title, lastTrackTitle).take(48)
            } else {
                stringContext.getString(R.string.shortcut_resume_long)
            }
            val icon = IconCompat.createWithResource(context, android.R.drawable.ic_media_play)
            val shortcuts = listOf(
                ShortcutInfoCompat.Builder(context, "dyn_resume")
                    .setShortLabel(resumeShortLabel)
                    .setLongLabel(resumeLongLabel)
                    .setIcon(icon)
                    .setIntent(
                        Intent(context, MainActivity::class.java).apply {
                            action = ACTION_RESUME
                        },
                    )
                    .build(),
                ShortcutInfoCompat.Builder(context, "dyn_shuffle_favorites")
                    .setShortLabel(stringContext.getString(R.string.shortcut_shuffle_fav_short))
                    .setLongLabel(stringContext.getString(R.string.shortcut_shuffle_fav_long))
                    .setIcon(icon)
                    .setIntent(
                        Intent(context, MainActivity::class.java).apply {
                            action = ACTION_SHUFFLE_FAVORITES
                        },
                    )
                    .build(),
                ShortcutInfoCompat.Builder(context, "dyn_search")
                    .setShortLabel(stringContext.getString(R.string.shortcut_search_short))
                    .setLongLabel(stringContext.getString(R.string.shortcut_search_long))
                    .setIcon(icon)
                    .setIntent(
                        Intent(context, MainActivity::class.java).apply {
                            action = ACTION_SEARCH
                        },
                    )
                    .build(),
            )
            if (ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)) {
                lastPublishedKey = candidateKey
            }
        }
    }
}
