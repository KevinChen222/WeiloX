package com.amplayer.navidrome.core.source

import java.util.Locale

/**
 * Target entity kind passed to plugin `getShareLink(itemType, item)` hooks.
 */
enum class PluginShareTargetType(val wireKey: String) {
    SONG("song"),
    ALBUM("album"),
    PLAYLIST("playlist"),
    ARTIST("artist"),
    PODCAST("podcast"),
    PODCAST_EPISODE("podcast_episode"),
    ;

    companion object {
        fun fromWireKey(raw: String?): PluginShareTargetType? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "song", "music", "track" -> SONG
                "album" -> ALBUM
                "playlist", "sheet" -> PLAYLIST
                "artist", "singer" -> ARTIST
                "podcast", "radio", "djradio", "show" -> PODCAST
                "podcast_episode", "episode", "program", "voice" -> PODCAST_EPISODE
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }
    }
}

/**
 * Validated external HTTP(S) share link returned by a plugin `getShareLink` hook or entity payload.
 */
data class PluginShareLinkResult(
    val url: String,
    val title: String? = null,
    val text: String? = null,
) {
    init {
        require(url.isNotBlank()) { "PluginShareLinkResult url must not be blank" }
    }
}
