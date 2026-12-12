package com.amplayer.navidrome.core.source

/**
 * Selects how audio playback is executed for a given [MusicSource].
 */
enum class PlaybackBackendMode {
    /** Standard Media3 ExoPlayer pipeline fed by resolved local or HTTP/HTTPS stream URIs. */
    MEDIA3_URL,

    /** Playback delegated to a source-owned DRM player backend outside Media3's URL data source. */
    DELEGATED_DRM,
}

/**
 * Capability flags advertised by a music source so playback, caching, downloading, DSP, and UI
 * layers can gate features cleanly without hardcoding source-specific assumptions.
 */
data class SourceCapabilities(
    val playbackBackendMode: PlaybackBackendMode = PlaybackBackendMode.MEDIA3_URL,
    val supportsDownload: Boolean = false,
    val supportsStreamCache: Boolean = false,
    val supportsPreload: Boolean = false,
    val supportsDsp: Boolean = true,
    val supportsFullCatalogSync: Boolean = false,
    val supportsSearch: Boolean = true,
    val supportsLyrics: Boolean = false,
    val supportsHomeFeed: Boolean = false,
    val supportsTopLists: Boolean = false,
    val supportsRecommendSheets: Boolean = false,
    val supportsImportLink: Boolean = false,
    val supportsUserAuth: Boolean = false,
    val supportsBitPerfectOutput: Boolean = true,
    val supportsCrossfade: Boolean = true,
    val attributionBrandLabel: String? = null,
    // Account-backed user library read capabilities
    val supportsUserPlaylists: Boolean = false,
    val supportsUserLikedSongs: Boolean = false,
    val supportsUserSavedAlbums: Boolean = false,
    val supportsUserFollowedArtists: Boolean = false,
    val supportsUserRecentSongs: Boolean = false,
    // Personalized home / discovery capabilities
    val supportsDailyRecommendSongs: Boolean = false,
    val supportsDailyRecommendPlaylists: Boolean = false,
    val supportsPersonalFm: Boolean = false,
    // Optional account write / mutation capabilities
    val supportsSongLikeMutation: Boolean = false,
    val supportsCollectionSaveMutation: Boolean = false,
    val supportsPlaylistCreate: Boolean = false,
    val supportsPlaylistEditTracks: Boolean = false,
    val supportsPlaylistDelete: Boolean = false,
    // Audio quality catalog capability
    val supportsQualityCatalog: Boolean = false,
    // Optional discovery & playlist management extensions
    val supportsSearchSuggestions: Boolean = false,
    val supportsPlaylistRename: Boolean = false,
    val supportsPlaylistReorder: Boolean = false,
    // Podcast capabilities
    val supportsPodcasts: Boolean = false,
    val supportsUserSubscribedPodcasts: Boolean = false,
    val supportsRecommendPodcasts: Boolean = false,
    // Flexible plugin extension capabilities
    val supportsCustomLibrarySections: Boolean = false,
    val supportsCustomHomeSections: Boolean = false,
) {
    val isDelegatedDrm: Boolean
        get() = playbackBackendMode == PlaybackBackendMode.DELEGATED_DRM

    val supportsAnyUserLibrary: Boolean
        get() = supportsUserPlaylists ||
            supportsUserLikedSongs ||
            supportsUserSavedAlbums ||
            supportsUserFollowedArtists ||
            supportsUserRecentSongs ||
            supportsUserSubscribedPodcasts ||
            supportsCustomLibrarySections

    val supportsAnyDailyRecommend: Boolean
        get() = supportsDailyRecommendSongs || supportsDailyRecommendPlaylists

    companion object {
        val SUBSONIC_DEFAULT = SourceCapabilities(
            playbackBackendMode = PlaybackBackendMode.MEDIA3_URL,
            supportsDownload = true,
            supportsStreamCache = true,
            supportsPreload = true,
            supportsDsp = true,
            supportsFullCatalogSync = true,
            supportsSearch = true,
            supportsLyrics = true,
            supportsHomeFeed = true,
            supportsTopLists = false,
            supportsRecommendSheets = false,
            supportsImportLink = false,
            supportsUserAuth = false,
            supportsBitPerfectOutput = true,
            supportsCrossfade = true,
        )

        val LOCAL_FOLDER_DEFAULT = SourceCapabilities(
            playbackBackendMode = PlaybackBackendMode.MEDIA3_URL,
            supportsDownload = false,
            supportsStreamCache = false,
            supportsPreload = false,
            supportsDsp = true,
            supportsFullCatalogSync = true,
            supportsSearch = true,
            supportsLyrics = true,
            supportsHomeFeed = true,
            supportsTopLists = false,
            supportsRecommendSheets = false,
            supportsImportLink = false,
            supportsUserAuth = false,
            supportsBitPerfectOutput = true,
            supportsCrossfade = true,
        )

        val PLUGIN_DEFAULT = SourceCapabilities(
            playbackBackendMode = PlaybackBackendMode.MEDIA3_URL,
            supportsDownload = true,
            supportsStreamCache = false,
            supportsPreload = true,
            supportsDsp = true,
            supportsFullCatalogSync = false,
            supportsSearch = true,
            supportsLyrics = false,
            supportsHomeFeed = false,
            supportsTopLists = false,
            supportsRecommendSheets = false,
            supportsImportLink = false,
            supportsUserAuth = false,
            supportsBitPerfectOutput = true,
            supportsCrossfade = true,
        )

        val DELEGATED_DRM_DEFAULT = SourceCapabilities(
            playbackBackendMode = PlaybackBackendMode.DELEGATED_DRM,
            supportsDownload = false,
            supportsStreamCache = false,
            supportsPreload = false,
            supportsDsp = false,
            supportsFullCatalogSync = false,
            supportsSearch = true,
            supportsLyrics = false,
            supportsHomeFeed = true,
            supportsTopLists = false,
            supportsRecommendSheets = false,
            supportsImportLink = false,
            supportsUserAuth = true,
            supportsBitPerfectOutput = false,
            supportsCrossfade = false,
        )
    }
}
