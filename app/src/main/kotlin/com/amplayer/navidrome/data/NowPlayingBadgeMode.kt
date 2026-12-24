package com.amplayer.navidrome.data

enum class NowPlayingBadgeMode {
    QUALITY_LABEL,
    CODEC_FORMAT,
    ;

    companion object {
        val Default: NowPlayingBadgeMode = QUALITY_LABEL

        fun fromNameOrDefault(raw: String?): NowPlayingBadgeMode {
            val trimmed = raw?.trim() ?: return Default
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) } ?: Default
        }
    }
}
