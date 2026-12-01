package com.amplayer.navidrome.local

import kotlinx.serialization.Serializable

/** Rules for local folder scans. Construct a new instance to restore every default. */
@Serializable
data class LocalScannerConfig(
    val artistSeparators: List<String> = listOf("/", "，", ",", "feat.", "&", "with", "×", ";"),
    val composerSeparators: List<String> = listOf("/", "，", ",", "feat.", "&", "with", ";"),
    val genreSeparators: List<String> = listOf("/", ","),
    val unsplitArtists: List<String> = listOf(
        "AC/DC",
        "SOIL&\"PIMP\"SESSIONS",
        "Prince & The Revolution",
        "Tyler, The Creator",
        "Black Country, New Road",
    ),
    val tagEncoding: String = "AUTO",
    val m3uAlwaysUtf8: Boolean = true,
    val parseCue: Boolean = true,
)
