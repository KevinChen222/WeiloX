package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy

/**
 * Canonical registry of the 62 top-level MusicFree / WeiloX JavaScript hook names and
 * single-source mapping from exported hooks + declarative metadata to [SourceCapabilities].
 */
internal object PluginHookRegistry {

    const val SEARCH = "search"
    const val GET_MEDIA_SOURCE = "getMediaSource"
    const val GET_LYRIC = "getLyric"
    const val GET_ALBUM_INFO = "getAlbumInfo"
    const val GET_MUSIC_SHEET_INFO = "getMusicSheetInfo"
    const val GET_ARTIST_WORKS = "getArtistWorks"
    const val GET_ARTIST_INFO = "getArtistInfo"
    const val GET_ARTIST_SECTIONS = "getArtistSections"
    const val GET_ARTIST_SECTION_ITEMS = "getArtistSectionItems"
    const val GET_TOP_LISTS = "getTopLists"
    const val GET_TOP_LIST_DETAIL = "getTopListDetail"
    const val GET_RECOMMEND_SHEET_TAGS = "getRecommendSheetTags"
    const val GET_RECOMMEND_SHEETS_BY_TAG = "getRecommendSheetsByTag"
    const val IMPORT_MUSIC_SHEET = "importMusicSheet"
    const val IMPORT_MUSIC_ITEM = "importMusicItem"
    const val GET_AUTH_STATUS = "getAuthStatus"
    const val LOGOUT = "logout"
    const val GET_USER_PLAYLISTS = "getUserPlaylists"
    const val GET_USER_LIKED_SONGS = "getUserLikedSongs"
    const val GET_USER_LIKED_SONG_IDS = "getUserLikedSongIds"
    const val GET_USER_SAVED_ALBUMS = "getUserSavedAlbums"
    const val GET_USER_FOLLOWED_ARTISTS = "getUserFollowedArtists"
    const val GET_USER_RECENT_SONGS = "getUserRecentSongs"
    const val GET_DAILY_RECOMMEND_SONGS = "getDailyRecommendSongs"
    const val GET_DAILY_RECOMMEND_PLAYLISTS = "getDailyRecommendPlaylists"
    const val GET_PERSONAL_FM = "getPersonalFm"
    const val SET_SONG_LIKED = "setSongLiked"
    const val CHECK_COLLECTION_SAVED = "checkCollectionSaved"
    const val SET_COLLECTION_SAVED = "setCollectionSaved"
    const val CREATE_PLAYLIST = "createPlaylist"
    const val DELETE_PLAYLIST = "deletePlaylist"
    const val ADD_SONGS_TO_PLAYLIST = "addSongsToPlaylist"
    const val REMOVE_SONGS_FROM_PLAYLIST = "removeSongsFromPlaylist"
    const val GET_AVAILABLE_QUALITIES = "getAvailableQualities"
    const val GET_SEARCH_SUGGESTIONS = "getSearchSuggestions"
    const val RENAME_PLAYLIST = "renamePlaylist"
    const val REORDER_PLAYLIST_TRACKS = "reorderPlaylistTracks"
    const val GET_PODCAST_INFO = "getPodcastInfo"
    const val GET_PODCAST_EPISODES = "getPodcastEpisodes"
    const val GET_USER_SUBSCRIBED_PODCASTS = "getUserSubscribedPodcasts"
    const val GET_RECOMMEND_PODCASTS = "getRecommendPodcasts"
    const val GET_LIBRARY_SECTIONS = "getLibrarySections"
    const val GET_LIBRARY_SECTION_ITEMS = "getLibrarySectionItems"
    const val GET_HOME_SECTIONS = "getHomeSections"
    const val ACQUIRE_DRM_LICENSE = "acquireDrmLicense"
    const val GET_SHARE_LINK = "getShareLink"
    const val GET_SHARE_URL_ALIAS = "getShareUrl"
    const val SET_SONG_RATING = "setSongRating"
    const val GET_PLAY_QUEUE = "getPlayQueue"
    const val SAVE_PLAY_QUEUE = "savePlayQueue"
    const val GET_COVER_ART = "getCoverArt"
    const val SCROBBLE = "scrobble"
    const val GET_SIMILAR_SONGS = "getSimilarSongs"
    const val GET_RANDOM_SONGS = "getRandomSongs"
    const val UPDATE_PLAYLIST_METADATA = "updatePlaylistMetadata"
    const val REPLACE_PLAYLIST_TRACKS = "replacePlaylistTracks"
    const val LIST_SHARES = "listShares"
    const val DELETE_SHARE = "deleteShare"
    const val GET_MUSIC_FOLDERS = "getMusicFolders"
    const val GET_GENRES = "getGenres"
    const val SYNC_CATALOG_PAGE = "syncCatalogPage"
    const val GET_ANIMATED_ARTWORK = "getAnimatedArtwork"
    const val GET_PLAYBACK_CONTINUATION = "getPlaybackContinuation"

    val ALL_HOOKS: List<String> = listOf(
        SEARCH, GET_MEDIA_SOURCE, GET_LYRIC, GET_ALBUM_INFO, GET_MUSIC_SHEET_INFO,
        GET_ARTIST_WORKS, GET_ARTIST_INFO, GET_ARTIST_SECTIONS, GET_ARTIST_SECTION_ITEMS,
        GET_TOP_LISTS, GET_TOP_LIST_DETAIL, GET_RECOMMEND_SHEET_TAGS,
        GET_RECOMMEND_SHEETS_BY_TAG, IMPORT_MUSIC_SHEET, IMPORT_MUSIC_ITEM,
        GET_AUTH_STATUS, LOGOUT,
        GET_USER_PLAYLISTS, GET_USER_LIKED_SONGS, GET_USER_LIKED_SONG_IDS,
        GET_USER_SAVED_ALBUMS, GET_USER_FOLLOWED_ARTISTS, GET_USER_RECENT_SONGS,
        GET_DAILY_RECOMMEND_SONGS, GET_DAILY_RECOMMEND_PLAYLISTS, GET_PERSONAL_FM,
        SET_SONG_LIKED, CHECK_COLLECTION_SAVED, SET_COLLECTION_SAVED,
        CREATE_PLAYLIST, DELETE_PLAYLIST, ADD_SONGS_TO_PLAYLIST, REMOVE_SONGS_FROM_PLAYLIST,
        GET_AVAILABLE_QUALITIES,
        GET_SEARCH_SUGGESTIONS, RENAME_PLAYLIST, REORDER_PLAYLIST_TRACKS,
        GET_PODCAST_INFO, GET_PODCAST_EPISODES, GET_USER_SUBSCRIBED_PODCASTS, GET_RECOMMEND_PODCASTS,
        GET_LIBRARY_SECTIONS, GET_LIBRARY_SECTION_ITEMS, GET_HOME_SECTIONS,
        ACQUIRE_DRM_LICENSE,
        GET_SHARE_LINK, SET_SONG_RATING,
        GET_PLAY_QUEUE, SAVE_PLAY_QUEUE,
        GET_COVER_ART, SCROBBLE, GET_SIMILAR_SONGS, GET_RANDOM_SONGS,
        UPDATE_PLAYLIST_METADATA, REPLACE_PLAYLIST_TRACKS,
        LIST_SHARES, DELETE_SHARE,
        GET_MUSIC_FOLDERS, GET_GENRES, SYNC_CATALOG_PAGE, GET_ANIMATED_ARTWORK,
        GET_PLAYBACK_CONTINUATION,
    )

    fun synthesizePrimaryCapabilities(
        methods: Set<String>,
        searchTypes: Set<PluginSearchType>,
        authSpec: PluginAuthSpec,
        requestPolicy: PluginRequestPolicy,
        defaultAudioByteCachePolicy: StreamCachePolicy,
        hasDeclarativeLibrarySections: Boolean,
    ): SourceCapabilities {
        val supportsStream = GET_MEDIA_SOURCE in methods
        val supportsTopLists = GET_TOP_LISTS in methods
        val supportsRecommend = GET_RECOMMEND_SHEETS_BY_TAG in methods
        val supportsDailyRecommendPlaylists = GET_DAILY_RECOMMEND_PLAYLISTS in methods
        val supportsUserSubscribedPodcasts = GET_USER_SUBSCRIBED_PODCASTS in methods
        val supportsRecommendPodcasts = GET_RECOMMEND_PODCASTS in methods
        val supportsPodcasts = searchTypes.any {
            it == PluginSearchType.PODCAST || it == PluginSearchType.PODCAST_EPISODE
        } ||
            GET_PODCAST_INFO in methods ||
            GET_PODCAST_EPISODES in methods ||
            supportsUserSubscribedPodcasts ||
            supportsRecommendPodcasts
        val supportsCustomLibrarySections = GET_LIBRARY_SECTION_ITEMS in methods &&
            (hasDeclarativeLibrarySections || GET_LIBRARY_SECTIONS in methods)
        val supportsCustomHomeSections = GET_HOME_SECTIONS in methods

        val base = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsDownload = supportsStream,
            supportsStreamCache = supportsStream && defaultAudioByteCachePolicy == StreamCachePolicy.ALLOW,
            supportsPreload = supportsStream,
            supportsFullCatalogSync = SYNC_CATALOG_PAGE in methods,
            supportsSearch = SEARCH in methods,
            supportsLyrics = GET_LYRIC in methods,
            supportsHomeFeed = supportsTopLists ||
                supportsRecommend ||
                supportsDailyRecommendPlaylists ||
                supportsRecommendPodcasts ||
                supportsCustomHomeSections,
            supportsTopLists = supportsTopLists,
            supportsRecommendSheets = supportsRecommend,
            supportsImportLink = IMPORT_MUSIC_SHEET in methods || IMPORT_MUSIC_ITEM in methods,
            supportsUserAuth = authSpec.hasAnyAuthMethod,
            supportsUserPlaylists = GET_USER_PLAYLISTS in methods,
            supportsUserLikedSongs = GET_USER_LIKED_SONGS in methods || GET_USER_LIKED_SONG_IDS in methods,
            supportsUserSavedAlbums = GET_USER_SAVED_ALBUMS in methods,
            supportsUserFollowedArtists = GET_USER_FOLLOWED_ARTISTS in methods,
            supportsUserRecentSongs = GET_USER_RECENT_SONGS in methods,
            supportsDailyRecommendSongs = GET_DAILY_RECOMMEND_SONGS in methods,
            supportsDailyRecommendPlaylists = supportsDailyRecommendPlaylists,
            supportsPersonalFm = GET_PERSONAL_FM in methods,
            supportsSongLikeMutation = SET_SONG_LIKED in methods,
            supportsCollectionSaveMutation = SET_COLLECTION_SAVED in methods,
            supportsPlaylistCreate = CREATE_PLAYLIST in methods,
            supportsPlaylistEditTracks = ADD_SONGS_TO_PLAYLIST in methods || REMOVE_SONGS_FROM_PLAYLIST in methods,
            supportsPlaylistDelete = DELETE_PLAYLIST in methods,
            supportsQualityCatalog = GET_AVAILABLE_QUALITIES in methods,
            supportsSearchSuggestions = GET_SEARCH_SUGGESTIONS in methods,
            supportsPlaylistRename = RENAME_PLAYLIST in methods,
            supportsPlaylistReorder = REORDER_PLAYLIST_TRACKS in methods,
            supportsPodcasts = supportsPodcasts,
            supportsUserSubscribedPodcasts = supportsUserSubscribedPodcasts,
            supportsRecommendPodcasts = supportsRecommendPodcasts,
            supportsCustomLibrarySections = supportsCustomLibrarySections,
            supportsCustomHomeSections = supportsCustomHomeSections,
            supportsShareLink = GET_SHARE_LINK in methods || GET_SHARE_URL_ALIAS in methods,
            supportsSongRating = SET_SONG_RATING in methods,
            supportsRemotePlayQueue = GET_PLAY_QUEUE in methods || SAVE_PLAY_QUEUE in methods,
            supportsArtistInfo = GET_ARTIST_INFO in methods,
            supportsArtistSections = GET_ARTIST_SECTIONS in methods,
            supportsArtistSectionItems = GET_ARTIST_SECTION_ITEMS in methods,
            supportsCoverArtResolution = GET_COVER_ART in methods,
            supportsScrobble = SCROBBLE in methods,
            supportsSimilarSongs = GET_SIMILAR_SONGS in methods,
            supportsRandomSongs = GET_RANDOM_SONGS in methods,
            supportsPlaylistMetadataUpdate = UPDATE_PLAYLIST_METADATA in methods,
            supportsPlaylistTrackReplacement = REPLACE_PLAYLIST_TRACKS in methods,
            supportsShareManagement = LIST_SHARES in methods || DELETE_SHARE in methods,
            supportsMusicFolders = GET_MUSIC_FOLDERS in methods,
            supportsGenres = GET_GENRES in methods,
            supportsAnimatedArtwork = GET_ANIMATED_ARTWORK in methods,
            supportsPlaybackContinuation = GET_PLAYBACK_CONTINUATION in methods,
        )
        return requestPolicy.applyTo(base).let { merged ->
            if (supportsStream) merged else merged.copy(supportsDownload = false, supportsPreload = false)
        }
    }
}
