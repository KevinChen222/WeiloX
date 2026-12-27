package com.amplayer.navidrome.core.source

import kotlinx.serialization.Serializable

/**
 * Selects how audio playback is executed for a given [MusicSource].
 */
@Serializable
enum class PlaybackBackendMode {
    /** Standard Media3 ExoPlayer pipeline fed by resolved local or HTTP/HTTPS stream URIs. */
    MEDIA3_URL,

    /** Playback delegated to a source-owned DRM player backend outside Media3's URL data source. */
    DELEGATED_DRM,
}

data class PlaybackCapabilities(
    val playbackBackendMode: PlaybackBackendMode,
    val supportsDownload: Boolean,
    val supportsStreamCache: Boolean,
    val supportsPreload: Boolean,
    val supportsDsp: Boolean,
    val supportsBitPerfectOutput: Boolean,
    val supportsCrossfade: Boolean,
    val supportsQualityCatalog: Boolean,
    val supportsCoverArtResolution: Boolean = false,
    val supportsAnimatedArtwork: Boolean = false,
    val supportsPlaybackContinuation: Boolean = false,
)

data class DiscoveryCapabilities(
    val supportsFullCatalogSync: Boolean,
    val supportsSearch: Boolean,
    val supportsSearchSuggestions: Boolean,
    val supportsLyrics: Boolean,
    val supportsHomeFeed: Boolean,
    val supportsTopLists: Boolean,
    val supportsRecommendSheets: Boolean,
    val supportsDailyRecommendSongs: Boolean,
    val supportsDailyRecommendPlaylists: Boolean,
    val supportsPersonalFm: Boolean,
    val supportsImportLink: Boolean,
    val supportsShareLink: Boolean = false,
    val supportsArtistInfo: Boolean = false,
    val supportsArtistAppearsOn: Boolean = false,
    val supportsArtistSections: Boolean = false,
    val supportsArtistSectionItems: Boolean = false,
    val supportsSimilarSongs: Boolean = false,
    val supportsRandomSongs: Boolean = false,
    val supportsShareManagement: Boolean = false,
    val supportsMusicFolders: Boolean = false,
    val supportsGenres: Boolean = false,
)

data class AccountLibraryCapabilities(
    val supportsUserAuth: Boolean,
    val supportsUserPlaylists: Boolean,
    val supportsUserLikedSongs: Boolean,
    val supportsUserSavedAlbums: Boolean,
    val supportsUserFollowedArtists: Boolean,
    val supportsUserRecentSongs: Boolean,
    val supportsSongLikeMutation: Boolean,
    val supportsCollectionSaveMutation: Boolean,
    val supportsSongRating: Boolean = false,
    val supportsRemotePlayQueue: Boolean = false,
    val supportsScrobble: Boolean = false,
)

data class PlaylistWriteCapabilities(
    val supportsPlaylistCreate: Boolean,
    val supportsPlaylistEditTracks: Boolean,
    val supportsPlaylistDelete: Boolean,
    val supportsPlaylistRename: Boolean,
    val supportsPlaylistReorder: Boolean,
    val supportsPlaylistMetadataUpdate: Boolean = false,
    val supportsPlaylistTrackReplacement: Boolean = false,
)

data class PodcastCapabilities(
    val supportsPodcasts: Boolean,
    val supportsUserSubscribedPodcasts: Boolean,
    val supportsRecommendPodcasts: Boolean,
)

data class ExtensionCapabilities(
    val supportsCustomLibrarySections: Boolean,
    val supportsCustomHomeSections: Boolean,
)

/**
 * Capability flags advertised by a music source so playback, caching, downloading, DSP, and UI
 * layers can gate features cleanly without hardcoding source-specific assumptions.
 *
 * Flat `@Serializable` primary constructor matches `registry.json` v5 wire fields 1:1, while
 * computed sub-capability views ([playback], [discovery], [accountLibrary], [playlistWrite],
 * [podcast], [extensions]) group related flags by domain without adding extra JSON keys.
 */
@Serializable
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
    // Share link, rating, & cloud play queue capabilities
    val supportsShareLink: Boolean = false,
    val supportsSongRating: Boolean = false,
    val supportsRemotePlayQueue: Boolean = false,
    // Artist biography / similar-artists, guest appearances & declarative artist sections
    val supportsArtistInfo: Boolean = false,
    val supportsArtistAppearsOn: Boolean = false,
    val supportsArtistSections: Boolean = false,
    val supportsArtistSectionItems: Boolean = false,
    // Cover art resolution, scrobble, radio discovery, extended playlist writes, share management & catalog taxonomy
    val supportsCoverArtResolution: Boolean = false,
    val supportsScrobble: Boolean = false,
    val supportsSimilarSongs: Boolean = false,
    val supportsRandomSongs: Boolean = false,
    val supportsPlaylistMetadataUpdate: Boolean = false,
    val supportsPlaylistTrackReplacement: Boolean = false,
    val supportsShareManagement: Boolean = false,
    val supportsMusicFolders: Boolean = false,
    val supportsGenres: Boolean = false,
    val supportsAnimatedArtwork: Boolean = false,
    val supportsPlaybackContinuation: Boolean = false,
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

    val playback: PlaybackCapabilities
        get() = PlaybackCapabilities(
            playbackBackendMode = playbackBackendMode,
            supportsDownload = supportsDownload,
            supportsStreamCache = supportsStreamCache,
            supportsPreload = supportsPreload,
            supportsDsp = supportsDsp,
            supportsBitPerfectOutput = supportsBitPerfectOutput,
            supportsCrossfade = supportsCrossfade,
            supportsQualityCatalog = supportsQualityCatalog,
            supportsCoverArtResolution = supportsCoverArtResolution,
            supportsAnimatedArtwork = supportsAnimatedArtwork,
            supportsPlaybackContinuation = supportsPlaybackContinuation,
        )

    val discovery: DiscoveryCapabilities
        get() = DiscoveryCapabilities(
            supportsFullCatalogSync = supportsFullCatalogSync,
            supportsSearch = supportsSearch,
            supportsSearchSuggestions = supportsSearchSuggestions,
            supportsLyrics = supportsLyrics,
            supportsHomeFeed = supportsHomeFeed,
            supportsTopLists = supportsTopLists,
            supportsRecommendSheets = supportsRecommendSheets,
            supportsDailyRecommendSongs = supportsDailyRecommendSongs,
            supportsDailyRecommendPlaylists = supportsDailyRecommendPlaylists,
            supportsPersonalFm = supportsPersonalFm,
            supportsImportLink = supportsImportLink,
            supportsShareLink = supportsShareLink,
            supportsArtistInfo = supportsArtistInfo,
            supportsArtistAppearsOn = supportsArtistAppearsOn,
            supportsArtistSections = supportsArtistSections,
            supportsArtistSectionItems = supportsArtistSectionItems,
            supportsSimilarSongs = supportsSimilarSongs,
            supportsRandomSongs = supportsRandomSongs,
            supportsShareManagement = supportsShareManagement,
            supportsMusicFolders = supportsMusicFolders,
            supportsGenres = supportsGenres,
        )

    val accountLibrary: AccountLibraryCapabilities
        get() = AccountLibraryCapabilities(
            supportsUserAuth = supportsUserAuth,
            supportsUserPlaylists = supportsUserPlaylists,
            supportsUserLikedSongs = supportsUserLikedSongs,
            supportsUserSavedAlbums = supportsUserSavedAlbums,
            supportsUserFollowedArtists = supportsUserFollowedArtists,
            supportsUserRecentSongs = supportsUserRecentSongs,
            supportsSongLikeMutation = supportsSongLikeMutation,
            supportsCollectionSaveMutation = supportsCollectionSaveMutation,
            supportsSongRating = supportsSongRating,
            supportsRemotePlayQueue = supportsRemotePlayQueue,
            supportsScrobble = supportsScrobble,
        )

    val playlistWrite: PlaylistWriteCapabilities
        get() = PlaylistWriteCapabilities(
            supportsPlaylistCreate = supportsPlaylistCreate,
            supportsPlaylistEditTracks = supportsPlaylistEditTracks,
            supportsPlaylistDelete = supportsPlaylistDelete,
            supportsPlaylistRename = supportsPlaylistRename,
            supportsPlaylistReorder = supportsPlaylistReorder,
            supportsPlaylistMetadataUpdate = supportsPlaylistMetadataUpdate,
            supportsPlaylistTrackReplacement = supportsPlaylistTrackReplacement,
        )

    val podcast: PodcastCapabilities
        get() = PodcastCapabilities(
            supportsPodcasts = supportsPodcasts,
            supportsUserSubscribedPodcasts = supportsUserSubscribedPodcasts,
            supportsRecommendPodcasts = supportsRecommendPodcasts,
        )

    val extensions: ExtensionCapabilities
        get() = ExtensionCapabilities(
            supportsCustomLibrarySections = supportsCustomLibrarySections,
            supportsCustomHomeSections = supportsCustomHomeSections,
        )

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
            supportsShareLink = true,
            supportsSongRating = true,
            supportsRemotePlayQueue = true,
            supportsArtistInfo = true,
            supportsArtistAppearsOn = true,
            supportsCoverArtResolution = true,
            supportsScrobble = true,
            supportsSimilarSongs = true,
            supportsRandomSongs = true,
            supportsPlaylistMetadataUpdate = true,
            supportsPlaylistTrackReplacement = true,
            supportsShareManagement = true,
            supportsMusicFolders = true,
            supportsGenres = true,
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
            supportsSongRating = true,
            supportsArtistAppearsOn = true,
            supportsAnimatedArtwork = true,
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
