package com.amplayer.navidrome.data

import androidx.annotation.StringRes
import com.amplayer.navidrome.R

enum class ArtistPageStyle(
    val wireKey: String,
    @StringRes val labelRes: Int,
) {
    IOS_26("ios26", R.string.settings_artist_page_style_ios26),
    IOS_27("ios27", R.string.settings_artist_page_style_ios27),
    ;

    companion object {
        val Default: ArtistPageStyle = IOS_27

        fun fromWireKey(raw: String?, default: ArtistPageStyle = Default): ArtistPageStyle =
            fromWireKeyOrNull(raw) ?: default

        fun fromWireKeyOrNull(raw: String?): ArtistPageStyle? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull {
                it.wireKey.equals(trimmed, ignoreCase = true) ||
                    it.name.equals(trimmed, ignoreCase = true)
            }
        }
    }
}
