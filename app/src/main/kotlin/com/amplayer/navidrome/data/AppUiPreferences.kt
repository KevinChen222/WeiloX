package com.amplayer.navidrome.data

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.cover.AmImageLoaderFactory
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.LocalDirectorySortOrder
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.ServerId
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val Context.appUiPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "am_ui_preferences",
)

enum class AppLanguagePreference(
    val wireKey: String,
) {
    SYSTEM("system"),
    ZH_CN("zh-CN"),
    EN("en"),
    ;

    companion object {
        val Default: AppLanguagePreference = SYSTEM

        fun fromWireKey(raw: String?): AppLanguagePreference {
            val trimmed = raw?.trim() ?: return Default
            return when {
                trimmed.isEmpty() || trimmed.equals("system", ignoreCase = true) -> SYSTEM
                trimmed.equals("zh-CN", ignoreCase = true) ||
                    trimmed.equals("zh_CN", ignoreCase = true) ||
                    trimmed.equals("zh", ignoreCase = true) -> ZH_CN
                trimmed.equals("en", ignoreCase = true) ||
                    trimmed.startsWith("en-", ignoreCase = true) ||
                    trimmed.startsWith("en_", ignoreCase = true) -> EN
                else -> entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) } ?: Default
            }
        }
    }
}

enum class LibraryCategoryKey(
    val label: String,
    @StringRes val labelRes: Int,
) {
    DOWNLOADS("Downloads & Cache", R.string.library_category_downloads),
    PLAYLISTS("Playlists", R.string.library_category_playlists),
    ARTISTS("Artists", R.string.library_category_artists),
    ALBUMS("Albums", R.string.library_category_albums),
    SONGS("Songs", R.string.library_category_songs),
    GENRES("Genres", R.string.library_category_genres),
    STARRED("Favorites", R.string.library_category_starred),
    MUSIC_FOLDERS("Music Folders", R.string.library_category_music_folders),
    PODCASTS("Podcasts", R.string.library_category_podcasts),
    ;

    companion object {
        val DefaultOrder: ImmutableList<LibraryCategoryKey> = entries.toImmutableList()

        /**
         * Normalizes a persisted category order so unknown/duplicate entries are dropped and newly
         * introduced categories are backfilled safely:
         * - Legacy orders missing [DOWNLOADS] prepend [DOWNLOADS] at index 0 to match its historical
         *   top position while preserving the user's existing relative order for all other categories.
         * - Other missing categories (such as [SONGS]) are appended in their default relative order.
         */
        fun normalizeOrder(rawNames: List<String>): ImmutableList<LibraryCategoryKey> {
            if (rawNames.isEmpty()) return DefaultOrder
            val parsed = LinkedHashSet<LibraryCategoryKey>(entries.size)
            for (name in rawNames) {
                val entry = runCatching { valueOf(name.trim()) }.getOrNull()
                if (entry != null) {
                    parsed.add(entry)
                }
            }
            if (parsed.isEmpty()) return DefaultOrder
            val seen = LinkedHashSet<LibraryCategoryKey>(entries.size)
            if (DOWNLOADS !in parsed) {
                seen.add(DOWNLOADS)
            }
            seen.addAll(parsed)
            for (entry in entries) {
                seen.add(entry)
            }
            return seen.toList().toImmutableList()
        }
    }
}

enum class LibraryAlbumViewMode(
    val label: String,
    @StringRes val labelRes: Int,
) {
    GRID("Grid View", R.string.library_album_view_grid),
    LIST("List View", R.string.library_album_view_list),
    ;

    companion object {
        val Default: LibraryAlbumViewMode = GRID

        fun fromNameOrDefault(raw: String?): LibraryAlbumViewMode {
            val trimmed = raw?.trim() ?: return Default
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) } ?: Default
        }
    }
}

enum class TrackSwipeAction(
    val wireKey: String,
) {
    PLAY_NEXT("play_next"),
    PLAY_LATER("play_later"),
    TOGGLE_FAVORITE("toggle_favorite"),
    ADD_TO_PLAYLIST("add_to_playlist"),
    DOWNLOAD_OFFLINE("download_offline"),
    NONE("none"),
    ;

    companion object {
        val DefaultRight: TrackSwipeAction = PLAY_NEXT
        val DefaultLeft: TrackSwipeAction = PLAY_LATER

        fun fromWireKey(raw: String?, default: TrackSwipeAction): TrackSwipeAction =
            fromWireKeyOrNull(raw) ?: default

        fun fromWireKeyOrNull(raw: String?): TrackSwipeAction? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull {
                it.wireKey.equals(trimmed, ignoreCase = true) ||
                    it.name.equals(trimmed, ignoreCase = true)
            }
        }
    }
}

enum class HomeSectionKey(
    val wireKey: String,
    @StringRes val labelRes: Int,
) {
    RECENT("recent", R.string.bm_home_shelf_recent),
    NEWEST("newest", R.string.bm_home_shelf_newest),
    FREQUENT("frequent", R.string.bm_home_shelf_frequent),
    STARRED_ALBUMS("starred_albums", R.string.home_section_starred_albums),
    RANDOM_ALBUMS("random_albums", R.string.bm_home_shelf_random),
    RANDOM_SONGS("random_songs", R.string.home_section_random_songs),
    RANDOM_ARTISTS("random_artists", R.string.home_section_random_artists),
    ARTIST_RADIO("artist_radio", R.string.home_section_artist_radio),
    PLAYLISTS("playlists", R.string.home_section_playlists),
    GENRES("genres", R.string.home_section_genres),
    STARRED_SONGS("starred_songs", R.string.home_section_starred_songs),
    ;

    companion object {
        val DefaultOrder: ImmutableList<HomeSectionKey> = entries.toImmutableList()

        val DefaultHidden: ImmutableSet<HomeSectionKey> = persistentSetOf(
            RANDOM_SONGS,
            RANDOM_ARTISTS,
            ARTIST_RADIO,
            PLAYLISTS,
            GENRES,
            STARRED_SONGS,
        )

        val DefaultEnabled: ImmutableSet<HomeSectionKey> = entries
            .filterNot { it in DefaultHidden }
            .toImmutableSet()

        fun fromWireKeyOrNull(raw: String?): HomeSectionKey? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull {
                it.wireKey.equals(trimmed, ignoreCase = true) ||
                    it.name.equals(trimmed, ignoreCase = true)
            }
        }

        /**
         * Normalizes a persisted section order so duplicates are dropped and newly introduced
         * sections are appended in [DefaultOrder] for forward compatibility.
         */
        fun normalizeOrder(order: List<HomeSectionKey>): ImmutableList<HomeSectionKey> {
            if (order.isEmpty()) return DefaultOrder
            val seen = LinkedHashSet<HomeSectionKey>(entries.size)
            for (key in order) {
                seen.add(key)
            }
            for (entry in entries) {
                seen.add(entry)
            }
            return seen.toList().toImmutableList()
        }

        fun normalizeOrderFromRaw(rawKeys: List<String>): ImmutableList<HomeSectionKey> {
            if (rawKeys.isEmpty()) return DefaultOrder
            val parsed = rawKeys.mapNotNull(::fromWireKeyOrNull)
            return normalizeOrder(parsed)
        }

        fun parseHiddenFromRaw(rawKeys: Collection<String>): ImmutableSet<HomeSectionKey> =
            rawKeys.mapNotNull(::fromWireKeyOrNull).toImmutableSet()
    }
}

@Immutable
data class AppUiPrefsSnapshot(
    val themeModeName: String = DEFAULT_THEME_MODE_NAME,
    val appLanguage: AppLanguagePreference = AppLanguagePreference.SYSTEM,
    val glassTierName: String = DEFAULT_GLASS_TIER_NAME,
    val glassBlurStrength: Float = DEFAULT_GLASS_BLUR_STRENGTH,
    val hiddenLibraryCategories: ImmutableSet<LibraryCategoryKey> = emptySet<LibraryCategoryKey>().toImmutableSet(),
    val libraryCategoryOrder: ImmutableList<LibraryCategoryKey> = LibraryCategoryKey.DefaultOrder,
    val recentSearches: ImmutableList<String> = persistentListOf(),
    val customFontPath: String? = null,
    val customFontName: String? = null,
    val otherCacheLimitMb: Int = DEFAULT_OTHER_CACHE_LIMIT_MB,
    val cacheRefreshPreset: CacheRefreshPreset = CacheRefreshPreset.STANDARD,
    val customAvatarPath: String? = null,
    val customPlaylistCovers: ImmutableMap<String, String> = persistentMapOf(),
    val customArtistImages: ImmutableMap<String, String> = persistentMapOf(),
    val libraryAlbumSortOrder: LibraryAlbumSortOrder = LibraryAlbumSortOrder.RECENTLY_ADDED,
    val libraryAlbumViewMode: LibraryAlbumViewMode = LibraryAlbumViewMode.Default,
    val artistAlbumSortOrder: ArtistAlbumSortOrder = ArtistAlbumSortOrder.Default,
    val localDirectorySortOrder: LocalDirectorySortOrder = LocalDirectorySortOrder.Default,
    val librarySongSortOrder: LibrarySongSortOrder = LibrarySongSortOrder.Default,
    val nowPlayingBadgeMode: NowPlayingBadgeMode = NowPlayingBadgeMode.Default,
    val swipeRightAction: TrackSwipeAction = TrackSwipeAction.DefaultRight,
    val swipeLeftAction: TrackSwipeAction = TrackSwipeAction.DefaultLeft,
    val homeSectionOrder: ImmutableList<HomeSectionKey> = HomeSectionKey.DefaultOrder,
    val hiddenHomeSections: ImmutableSet<HomeSectionKey> = HomeSectionKey.DefaultHidden,
    val pluginHomeSectionOrders: ImmutableMap<String, ImmutableList<String>> = persistentMapOf(),
    val cloudQueueSyncEnabled: Boolean = DEFAULT_CLOUD_QUEUE_SYNC_ENABLED,
    val cloudQueueAutoResumeEnabled: Boolean = DEFAULT_CLOUD_QUEUE_AUTO_RESUME_ENABLED,
    val predictiveBackEnabled: Boolean = DEFAULT_PREDICTIVE_BACK_ENABLED,
    val pinnedBottomBarTabs: ImmutableList<AmTabDestination> = persistentListOf(),
    val includePrereleaseUpdates: Boolean = DEFAULT_INCLUDE_PRERELEASE_UPDATES,
    val artistPageStyle: ArtistPageStyle = ArtistPageStyle.Default,
) {
    /** Backward-compatible alias pointing to [otherCacheLimitMb]. */
    val imageCacheLimitMb: Int
        get() = otherCacheLimitMb

    val customArtworkState: CustomArtworkState
        get() = CustomArtworkState(
            playlistCovers = customPlaylistCovers,
            artistImages = customArtistImages,
        )
    val orderedLibraryCategories: ImmutableList<LibraryCategoryKey>
        get() = LibraryCategoryKey.normalizeOrder(libraryCategoryOrder.map { it.name })

    val visibleLibraryCategories: ImmutableList<LibraryCategoryKey>
        get() = orderedLibraryCategories
            .filterNot { it in hiddenLibraryCategories }
            .toImmutableList()

    val orderedHomeSections: ImmutableList<HomeSectionKey>
        get() = HomeSectionKey.normalizeOrder(homeSectionOrder)

    val enabledHomeSections: ImmutableSet<HomeSectionKey>
        get() = orderedHomeSections
            .filterNot { it in hiddenHomeSections }
            .toImmutableSet()

    fun pluginHomeSectionOrderFor(serverId: ServerId): ImmutableList<String> =
        pluginHomeSectionOrders[serverId.value] ?: persistentListOf()

    val bottomBarPrimaryTabs: ImmutableList<AmTabDestination>
        get() = AmTabDestination.resolvePrimaryTabs(pinnedBottomBarTabs)

    companion object {
        const val DEFAULT_THEME_MODE_NAME = "SYSTEM"
        const val DEFAULT_GLASS_TIER_NAME = "ULTRA_LIQUID_GLASS"
        const val DEFAULT_GLASS_BLUR_STRENGTH: Float = 1.0f
        const val MIN_GLASS_BLUR_STRENGTH: Float = 0.0f
        const val MAX_GLASS_BLUR_STRENGTH: Float = 2.0f
        const val DEFAULT_CLOUD_QUEUE_SYNC_ENABLED: Boolean = true
        const val DEFAULT_CLOUD_QUEUE_AUTO_RESUME_ENABLED: Boolean = false
        const val DEFAULT_PREDICTIVE_BACK_ENABLED: Boolean = false
        const val DEFAULT_INCLUDE_PRERELEASE_UPDATES: Boolean = false
        const val DEFAULT_OTHER_CACHE_LIMIT_MB = OtherCacheQuotaAllocation.DEFAULT_LIMIT_MB
        const val MIN_OTHER_CACHE_LIMIT_MB = OtherCacheQuotaAllocation.MIN_LIMIT_MB
        const val MAX_OTHER_CACHE_LIMIT_MB = OtherCacheQuotaAllocation.MAX_LIMIT_MB
        const val DEFAULT_IMAGE_CACHE_LIMIT_MB = DEFAULT_OTHER_CACHE_LIMIT_MB
        const val MIN_IMAGE_CACHE_LIMIT_MB = MIN_OTHER_CACHE_LIMIT_MB
        const val MAX_IMAGE_CACHE_LIMIT_MB = MAX_OTHER_CACHE_LIMIT_MB

        fun clampOtherCacheLimitMb(limitMb: Int): Int =
            OtherCacheQuotaAllocation.clampLimitMb(limitMb)

        fun clampImageCacheLimitMb(limitMb: Int): Int =
            clampOtherCacheLimitMb(limitMb)

        fun sanitizeGlassTierName(raw: String?): String =
            LiquidGlassTier.fromPersistedName(raw).name

        fun sanitizeGlassBlurStrength(raw: Float?): Float =
            if (raw != null && raw.isFinite()) {
                raw.coerceIn(MIN_GLASS_BLUR_STRENGTH, MAX_GLASS_BLUR_STRENGTH)
            } else {
                DEFAULT_GLASS_BLUR_STRENGTH
            }
    }
}

@Singleton
class AppUiPreferencesRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val context: Context?,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        dataStore = context.appUiPrefsDataStore,
        context = context,
    )

    @Volatile var latestThemeModeName: String = AppUiPrefsSnapshot.DEFAULT_THEME_MODE_NAME
        private set

    val preferences: Flow<AppUiPrefsSnapshot> = dataStore.data
        .catch { cause -> if (cause is IOException) emit(emptyPreferences()) else throw cause }
        .map { prefs ->
            val themeName = (prefs[KEY_THEME_MODE] ?: AppUiPrefsSnapshot.DEFAULT_THEME_MODE_NAME).also { latestThemeModeName = it }
            val appLanguage = prefs[KEY_APP_LANGUAGE]?.let(AppLanguagePreference::fromWireKey)
                ?: context?.let(::readPersistedAppLanguageOrNull)
                ?: context?.let(AppLocaleController::readCurrentLanguagePreference)
                ?: AppLanguagePreference.SYSTEM
            val glassTierName = AppUiPrefsSnapshot.sanitizeGlassTierName(prefs[KEY_GLASS_TIER])
            val glassBlurStrength = AppUiPrefsSnapshot.sanitizeGlassBlurStrength(
                prefs[KEY_GLASS_BLUR_STRENGTH],
            )
            val hiddenNames = prefs[KEY_HIDDEN_LIBRARY_CATEGORIES].orEmpty()
            val hiddenKeys = hiddenNames.mapNotNull { name ->
                runCatching { LibraryCategoryKey.valueOf(name) }.getOrNull()
            }.toImmutableSet()
            val categoryOrder = LibraryCategoryKey.normalizeOrder(
                (prefs[KEY_LIBRARY_CATEGORY_ORDER] ?: "")
                    .split(CATEGORY_ORDER_SEPARATOR)
                    .filter { it.isNotBlank() },
            )
            val libraryAlbumSortOrder = runCatching {
                prefs[KEY_LIBRARY_ALBUM_SORT_ORDER]?.let(LibraryAlbumSortOrder::valueOf)
            }.getOrNull() ?: LibraryAlbumSortOrder.RECENTLY_ADDED
            val libraryAlbumViewMode = LibraryAlbumViewMode.fromNameOrDefault(
                prefs[KEY_LIBRARY_ALBUM_VIEW_MODE],
            )
            val artistAlbumSortOrder = runCatching {
                prefs[KEY_ARTIST_ALBUM_SORT_ORDER]?.let(ArtistAlbumSortOrder::valueOf)
            }.getOrNull() ?: ArtistAlbumSortOrder.Default
            val localDirectorySortOrder = LocalDirectorySortOrder.fromNameOrDefault(
                prefs[KEY_LOCAL_DIRECTORY_SORT_ORDER],
            )
            val librarySongSortOrder = LibrarySongSortOrder.fromNameOrDefault(
                prefs[KEY_LIBRARY_SONG_SORT_ORDER],
            )
            val nowPlayingBadgeMode = NowPlayingBadgeMode.fromNameOrDefault(
                prefs[KEY_NOW_PLAYING_BADGE_MODE],
            )
            val swipeRightAction = TrackSwipeAction.fromWireKey(
                prefs[KEY_SWIPE_RIGHT_ACTION],
                default = TrackSwipeAction.DefaultRight,
            )
            val swipeLeftAction = TrackSwipeAction.fromWireKey(
                prefs[KEY_SWIPE_LEFT_ACTION],
                default = TrackSwipeAction.DefaultLeft,
            )
            val homeSectionOrder = HomeSectionKey.normalizeOrderFromRaw(
                (prefs[KEY_HOME_SECTION_ORDER] ?: "")
                    .split(CATEGORY_ORDER_SEPARATOR)
                    .filter { it.isNotBlank() },
            )
            val hiddenHomeSections = prefs[KEY_HIDDEN_HOME_SECTIONS]
                ?.let(HomeSectionKey::parseHiddenFromRaw)
                ?: HomeSectionKey.DefaultHidden
            val pluginHomeSectionOrders = PluginHomeSectionOrderCodec.decode(
                prefs[KEY_PLUGIN_HOME_SECTION_ORDERS],
            )
            val cloudQueueSyncEnabled = prefs[KEY_CLOUD_QUEUE_SYNC_ENABLED]
                ?: AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_SYNC_ENABLED
            val cloudQueueAutoResumeEnabled = prefs[KEY_CLOUD_QUEUE_AUTO_RESUME_ENABLED]
                ?: AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_AUTO_RESUME_ENABLED
            val predictiveBackEnabled = prefs[KEY_PREDICTIVE_BACK_ENABLED]
                ?: context?.let(::readPersistedPredictiveBackEnabled)
                ?: AppUiPrefsSnapshot.DEFAULT_PREDICTIVE_BACK_ENABLED
            val pinnedBottomBarTabs = AmTabDestination.parseExtraPinnedTabsFromRaw(
                (prefs[KEY_PINNED_BOTTOM_BAR_TABS] ?: "")
                    .split(CATEGORY_ORDER_SEPARATOR)
                    .filter { it.isNotBlank() },
            )
            val includePrereleaseUpdates = prefs[KEY_INCLUDE_PRERELEASE_UPDATES]
                ?: AppUiPrefsSnapshot.DEFAULT_INCLUDE_PRERELEASE_UPDATES
            val artistPageStyle = ArtistPageStyle.fromWireKey(prefs[KEY_ARTIST_PAGE_STYLE])
            val searches = (prefs[KEY_RECENT_SEARCHES] ?: "")
                .split(SEARCH_SEPARATOR)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toImmutableList()
            val customFontPath = prefs[KEY_CUSTOM_FONT_PATH]?.takeIf { it.isNotBlank() }
            val customFontName = prefs[KEY_CUSTOM_FONT_NAME]?.takeIf { it.isNotBlank() }
            val otherCacheLimitMb = AppUiPrefsSnapshot.clampOtherCacheLimitMb(
                prefs[KEY_OTHER_CACHE_LIMIT_MB]
                    ?: prefs[KEY_IMAGE_CACHE_LIMIT_MB]
                    ?: context?.let { AmImageLoaderFactory.readPersistedQuotaMb(it) }
                    ?: AppUiPrefsSnapshot.DEFAULT_OTHER_CACHE_LIMIT_MB,
            )
            val cacheRefreshPreset = CacheRefreshPreset.fromNameOrDefault(
                prefs[KEY_CACHE_REFRESH_PRESET]
                    ?: context?.let(::readPersistedCacheRefreshPresetName),
            )
            CacheRuntimePolicy.otherCacheLimitMb = otherCacheLimitMb
            CacheRuntimePolicy.refreshPreset = cacheRefreshPreset

            AppUiPrefsSnapshot(
                themeModeName = themeName,
                appLanguage = appLanguage,
                glassTierName = glassTierName,
                glassBlurStrength = glassBlurStrength,
                hiddenLibraryCategories = hiddenKeys,
                libraryCategoryOrder = categoryOrder,
                recentSearches = searches,
                customFontPath = customFontPath,
                customFontName = customFontName,
                otherCacheLimitMb = otherCacheLimitMb,
                cacheRefreshPreset = cacheRefreshPreset,
                customAvatarPath = prefs[KEY_CUSTOM_AVATAR_PATH]?.takeIf { it.isNotBlank() },
                customPlaylistCovers = CustomArtworkMapCodec.decode(prefs[KEY_CUSTOM_PLAYLIST_COVERS]),
                customArtistImages = CustomArtworkMapCodec.decode(prefs[KEY_CUSTOM_ARTIST_IMAGES]),
                libraryAlbumSortOrder = libraryAlbumSortOrder,
                libraryAlbumViewMode = libraryAlbumViewMode,
                artistAlbumSortOrder = artistAlbumSortOrder,
                localDirectorySortOrder = localDirectorySortOrder,
                librarySongSortOrder = librarySongSortOrder,
                nowPlayingBadgeMode = nowPlayingBadgeMode,
                swipeRightAction = swipeRightAction,
                swipeLeftAction = swipeLeftAction,
                homeSectionOrder = homeSectionOrder,
                hiddenHomeSections = hiddenHomeSections,
                pluginHomeSectionOrders = pluginHomeSectionOrders,
                cloudQueueSyncEnabled = cloudQueueSyncEnabled,
                cloudQueueAutoResumeEnabled = cloudQueueAutoResumeEnabled,
                predictiveBackEnabled = predictiveBackEnabled,
                pinnedBottomBarTabs = pinnedBottomBarTabs,
                includePrereleaseUpdates = includePrereleaseUpdates,
                artistPageStyle = artistPageStyle,
            )
        }

    suspend fun setThemeModeName(name: String) {
        latestThemeModeName = name
        dataStore.edit { it[KEY_THEME_MODE] = name }
    }

    suspend fun setAppLanguage(language: AppLanguagePreference) {
        dataStore.edit { prefs ->
            prefs[KEY_APP_LANGUAGE] = language.wireKey
        }
        val appContext = context ?: return
        withContext(Dispatchers.IO) {
            persistAppLanguage(appContext, language)
        }
    }

    suspend fun setGlassTierName(name: String) {
        dataStore.edit { prefs ->
            prefs[KEY_GLASS_TIER] = AppUiPrefsSnapshot.sanitizeGlassTierName(name)
        }
    }

    suspend fun setGlassBlurStrength(strength: Float) {
        dataStore.edit { prefs ->
            prefs[KEY_GLASS_BLUR_STRENGTH] = AppUiPrefsSnapshot.sanitizeGlassBlurStrength(strength)
        }
    }

    suspend fun setCustomAvatarPath(path: String?) {
        dataStore.edit { prefs ->
            if (path.isNullOrBlank()) prefs.remove(KEY_CUSTOM_AVATAR_PATH)
            else prefs[KEY_CUSTOM_AVATAR_PATH] = path
        }
    }

    suspend fun setCustomArtworkPath(
        kind: CustomArtworkKind,
        serverId: ServerId,
        entityId: String,
        path: String?,
    ): Map<String, String> {
        val prefKey = when (kind) {
            CustomArtworkKind.PLAYLIST_COVER -> KEY_CUSTOM_PLAYLIST_COVERS
            CustomArtworkKind.ARTIST_IMAGE -> KEY_CUSTOM_ARTIST_IMAGES
        }
        val storageKey = CustomArtworkKey.encode(serverId, entityId)
        var result: Map<String, String> = emptyMap()
        dataStore.edit { prefs ->
            val updated = CustomArtworkMapCodec.decode(prefs[prefKey]).toMutableMap()
            val cleanPath = path?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanPath == null) {
                updated.remove(storageKey)
            } else {
                updated[storageKey] = cleanPath
            }
            val encoded = CustomArtworkMapCodec.encode(updated)
            if (encoded == null) {
                prefs.remove(prefKey)
            } else {
                prefs[prefKey] = encoded
            }
            result = updated
        }
        return result
    }

    suspend fun clearCustomArtworkForServer(
        serverId: ServerId,
    ): Pair<Map<String, String>, Map<String, String>> {
        var remainingPlaylists: Map<String, String> = emptyMap()
        var remainingArtists: Map<String, String> = emptyMap()
        dataStore.edit { prefs ->
            val playlists = CustomArtworkMapCodec.decode(prefs[KEY_CUSTOM_PLAYLIST_COVERS])
                .filterKeys { !CustomArtworkKey.matchesServer(it, serverId) }
            val artists = CustomArtworkMapCodec.decode(prefs[KEY_CUSTOM_ARTIST_IMAGES])
                .filterKeys { !CustomArtworkKey.matchesServer(it, serverId) }
            CustomArtworkMapCodec.encode(playlists)?.let { prefs[KEY_CUSTOM_PLAYLIST_COVERS] = it }
                ?: prefs.remove(KEY_CUSTOM_PLAYLIST_COVERS)
            CustomArtworkMapCodec.encode(artists)?.let { prefs[KEY_CUSTOM_ARTIST_IMAGES] = it }
                ?: prefs.remove(KEY_CUSTOM_ARTIST_IMAGES)
            remainingPlaylists = playlists
            remainingArtists = artists
        }
        return remainingPlaylists to remainingArtists
    }

    suspend fun setCustomFont(path: String, displayName: String) {
        val cleanPath = path.trim()
        val cleanName = displayName.trim()
        if (cleanPath.isEmpty()) {
            clearCustomFont()
            return
        }
        dataStore.edit { prefs ->
            prefs[KEY_CUSTOM_FONT_PATH] = cleanPath
            if (cleanName.isNotEmpty()) {
                prefs[KEY_CUSTOM_FONT_NAME] = cleanName
            } else {
                prefs.remove(KEY_CUSTOM_FONT_NAME)
            }
        }
    }

    suspend fun clearCustomFont() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_CUSTOM_FONT_PATH)
            prefs.remove(KEY_CUSTOM_FONT_NAME)
        }
    }

    suspend fun setOtherCacheLimitMb(limitMb: Int) {
        val clamped = AppUiPrefsSnapshot.clampOtherCacheLimitMb(limitMb)
        CacheRuntimePolicy.otherCacheLimitMb = clamped
        dataStore.edit { prefs ->
            prefs[KEY_OTHER_CACHE_LIMIT_MB] = clamped
            prefs[KEY_IMAGE_CACHE_LIMIT_MB] = clamped
        }
        val appContext = context ?: return
        withContext(Dispatchers.IO) {
            AmImageLoaderFactory.persistQuotaMb(appContext, clamped)
            AmImageLoaderFactory.trimDiskCacheToQuota(appContext, clamped)
        }
    }

    suspend fun setImageCacheLimitMb(limitMb: Int) = setOtherCacheLimitMb(limitMb)

    suspend fun setCacheRefreshPreset(preset: CacheRefreshPreset) {
        CacheRuntimePolicy.refreshPreset = preset
        dataStore.edit { prefs ->
            prefs[KEY_CACHE_REFRESH_PRESET] = preset.name
        }
        val appContext = context ?: return
        withContext(Dispatchers.IO) {
            persistCacheRefreshPreset(appContext, preset)
        }
    }

    suspend fun toggleLibraryCategoryVisible(category: LibraryCategoryKey) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_HIDDEN_LIBRARY_CATEGORIES].orEmpty().toMutableSet()
            if (category.name in current) {
                current.remove(category.name)
            } else if (current.size < LibraryCategoryKey.entries.size - 1) {
                // Keep at least 1 category visible so Library never appears completely empty
                current.add(category.name)
            }
            prefs[KEY_HIDDEN_LIBRARY_CATEGORIES] = current
        }
    }

    suspend fun setLibraryCategoryOrder(order: List<LibraryCategoryKey>) {
        val normalized = LibraryCategoryKey.normalizeOrder(order.map { it.name })
        dataStore.edit { prefs ->
            prefs[KEY_LIBRARY_CATEGORY_ORDER] = normalized.joinToString(CATEGORY_ORDER_SEPARATOR) { it.name }
        }
    }

    suspend fun setLibraryAlbumSortOrder(order: LibraryAlbumSortOrder) {
        dataStore.edit { prefs ->
            prefs[KEY_LIBRARY_ALBUM_SORT_ORDER] = order.name
        }
    }

    suspend fun setArtistAlbumSortOrder(order: ArtistAlbumSortOrder) {
        dataStore.edit { prefs ->
            prefs[KEY_ARTIST_ALBUM_SORT_ORDER] = order.name
        }
    }

    suspend fun setLocalDirectorySortOrder(order: LocalDirectorySortOrder) {
        dataStore.edit { prefs ->
            prefs[KEY_LOCAL_DIRECTORY_SORT_ORDER] = order.name
        }
    }

    suspend fun setLibrarySongSortOrder(order: LibrarySongSortOrder) {
        dataStore.edit { prefs ->
            prefs[KEY_LIBRARY_SONG_SORT_ORDER] = order.name
        }
    }

    suspend fun setLibraryAlbumViewMode(mode: LibraryAlbumViewMode) {
        dataStore.edit { prefs ->
            prefs[KEY_LIBRARY_ALBUM_VIEW_MODE] = mode.name
        }
    }

    suspend fun setNowPlayingBadgeMode(mode: NowPlayingBadgeMode) {
        dataStore.edit { prefs ->
            prefs[KEY_NOW_PLAYING_BADGE_MODE] = mode.name
        }
    }

    suspend fun setSwipeRightAction(action: TrackSwipeAction) {
        dataStore.edit { prefs ->
            prefs[KEY_SWIPE_RIGHT_ACTION] = action.wireKey
        }
    }

    suspend fun setSwipeLeftAction(action: TrackSwipeAction) {
        dataStore.edit { prefs ->
            prefs[KEY_SWIPE_LEFT_ACTION] = action.wireKey
        }
    }

    suspend fun toggleHomeSection(key: HomeSectionKey) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_HIDDEN_HOME_SECTIONS]
                ?.let(HomeSectionKey::parseHiddenFromRaw)
                ?.toMutableSet()
                ?: HomeSectionKey.DefaultHidden.toMutableSet()
            if (key in current) {
                current.remove(key)
            } else {
                current.add(key)
            }
            prefs[KEY_HIDDEN_HOME_SECTIONS] = current.mapTo(LinkedHashSet()) { it.wireKey }
        }
    }

    suspend fun setHiddenHomeSections(hidden: Set<HomeSectionKey>) {
        dataStore.edit { prefs ->
            prefs[KEY_HIDDEN_HOME_SECTIONS] = hidden.mapTo(LinkedHashSet()) { it.wireKey }
        }
    }

    suspend fun setHomeSectionOrder(order: List<HomeSectionKey>) {
        val normalized = HomeSectionKey.normalizeOrder(order)
        dataStore.edit { prefs ->
            prefs[KEY_HOME_SECTION_ORDER] = normalized.joinToString(CATEGORY_ORDER_SEPARATOR) { it.wireKey }
        }
    }

    suspend fun resetHomeSectionsToDefault() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_HOME_SECTION_ORDER)
            prefs.remove(KEY_HIDDEN_HOME_SECTIONS)
        }
    }

    suspend fun setPluginHomeSectionOrder(serverId: ServerId, order: List<String>) {
        val key = serverId.value.trim()
        if (key.isEmpty()) return
        val cleaned = PluginHomeSectionOrderCodec.sanitizeOrder(order)
        dataStore.edit { prefs ->
            val updated = PluginHomeSectionOrderCodec.decode(prefs[KEY_PLUGIN_HOME_SECTION_ORDERS])
                .mapValuesTo(LinkedHashMap()) { (_, value) -> value.toList() }
            if (cleaned.isEmpty()) {
                updated.remove(key)
            } else {
                updated[key] = cleaned.toList()
            }
            val encoded = PluginHomeSectionOrderCodec.encode(updated)
            if (encoded == null) {
                prefs.remove(KEY_PLUGIN_HOME_SECTION_ORDERS)
            } else {
                prefs[KEY_PLUGIN_HOME_SECTION_ORDERS] = encoded
            }
        }
    }

    suspend fun resetPluginHomeSectionOrder(serverId: ServerId) {
        val key = serverId.value.trim()
        if (key.isEmpty()) return
        dataStore.edit { prefs ->
            val updated = PluginHomeSectionOrderCodec.decode(prefs[KEY_PLUGIN_HOME_SECTION_ORDERS])
                .mapValuesTo(LinkedHashMap()) { (_, value) -> value.toList() }
            if (updated.remove(key) == null) return@edit
            val encoded = PluginHomeSectionOrderCodec.encode(updated)
            if (encoded == null) {
                prefs.remove(KEY_PLUGIN_HOME_SECTION_ORDERS)
            } else {
                prefs[KEY_PLUGIN_HOME_SECTION_ORDERS] = encoded
            }
        }
    }

    suspend fun setAllPluginHomeSectionOrders(orders: Map<String, List<String>>) {
        val encoded = PluginHomeSectionOrderCodec.encode(orders)
        dataStore.edit { prefs ->
            if (encoded == null) {
                prefs.remove(KEY_PLUGIN_HOME_SECTION_ORDERS)
            } else {
                prefs[KEY_PLUGIN_HOME_SECTION_ORDERS] = encoded
            }
        }
    }

    suspend fun setCloudQueueSyncEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_CLOUD_QUEUE_SYNC_ENABLED] = enabled
        }
    }

    suspend fun setCloudQueueAutoResumeEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_CLOUD_QUEUE_AUTO_RESUME_ENABLED] = enabled
        }
    }

    suspend fun setPredictiveBackEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_PREDICTIVE_BACK_ENABLED] = enabled
        }
        val appContext = context ?: return
        withContext(Dispatchers.IO) {
            persistPredictiveBackEnabled(appContext, enabled)
        }
    }

    suspend fun setPinnedBottomBarTabs(tabs: List<AmTabDestination>) {
        val sanitized = AmTabDestination.sanitizeExtraPinnedTabs(tabs)
        dataStore.edit { prefs ->
            if (sanitized.isEmpty()) {
                prefs.remove(KEY_PINNED_BOTTOM_BAR_TABS)
            } else {
                prefs[KEY_PINNED_BOTTOM_BAR_TABS] = sanitized.joinToString(CATEGORY_ORDER_SEPARATOR) { it.wireKey }
            }
        }
    }

    suspend fun togglePinnedBottomBarTab(tab: AmTabDestination) {
        if (!tab.isPinnableExtra) return
        dataStore.edit { prefs ->
            val current = AmTabDestination.parseExtraPinnedTabsFromRaw(
                (prefs[KEY_PINNED_BOTTOM_BAR_TABS] ?: "")
                    .split(CATEGORY_ORDER_SEPARATOR)
                    .filter { it.isNotBlank() },
            ).toMutableList()
            if (tab in current) {
                current.remove(tab)
            } else if (current.size < AmTabDestination.MAX_EXTRA_PINNED_TABS) {
                current.add(tab)
            } else {
                return@edit
            }
            if (current.isEmpty()) {
                prefs.remove(KEY_PINNED_BOTTOM_BAR_TABS)
            } else {
                prefs[KEY_PINNED_BOTTOM_BAR_TABS] = current.joinToString(CATEGORY_ORDER_SEPARATOR) { it.wireKey }
            }
        }
    }

    suspend fun resetPinnedBottomBarTabs() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_PINNED_BOTTOM_BAR_TABS)
        }
    }

    suspend fun setIncludePrereleaseUpdates(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_INCLUDE_PRERELEASE_UPDATES] = enabled
        }
    }

    suspend fun setArtistPageStyle(style: ArtistPageStyle) {
        dataStore.edit { prefs ->
            prefs[KEY_ARTIST_PAGE_STYLE] = style.wireKey
        }
    }

    suspend fun recordRecentSearch(query: String) {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return
        dataStore.edit { prefs ->
            val existing = (prefs[KEY_RECENT_SEARCHES] ?: "")
                .split(SEARCH_SEPARATOR)
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(cleaned, ignoreCase = true) }
            val updated = (listOf(cleaned) + existing).take(MAX_RECENT_SEARCHES)
            prefs[KEY_RECENT_SEARCHES] = updated.joinToString(SEARCH_SEPARATOR)
        }
    }

    suspend fun clearRecentSearches() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_RECENT_SEARCHES)
        }
    }

    companion object {
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        internal val KEY_APP_LANGUAGE = stringPreferencesKey("app_language")
        private val KEY_GLASS_TIER = stringPreferencesKey("glass_tier")
        private val KEY_GLASS_BLUR_STRENGTH = floatPreferencesKey("glass_blur_strength")
        private val KEY_HIDDEN_LIBRARY_CATEGORIES = stringSetPreferencesKey("hidden_library_categories")
        internal val KEY_LIBRARY_CATEGORY_ORDER = stringPreferencesKey("library_category_order")
        internal val KEY_LIBRARY_ALBUM_SORT_ORDER = stringPreferencesKey("library_album_sort_order")
        internal val KEY_LIBRARY_ALBUM_VIEW_MODE = stringPreferencesKey("library_album_view_mode")
        internal val KEY_ARTIST_ALBUM_SORT_ORDER = stringPreferencesKey("artist_album_sort_order")
        internal val KEY_LOCAL_DIRECTORY_SORT_ORDER = stringPreferencesKey("local_directory_sort_order")
        internal val KEY_LIBRARY_SONG_SORT_ORDER = stringPreferencesKey("library_song_sort_order")
        internal val KEY_NOW_PLAYING_BADGE_MODE = stringPreferencesKey("now_playing_badge_mode")
        internal val KEY_SWIPE_RIGHT_ACTION = stringPreferencesKey("swipe_right_action")
        internal val KEY_SWIPE_LEFT_ACTION = stringPreferencesKey("swipe_left_action")
        internal val KEY_HOME_SECTION_ORDER = stringPreferencesKey("home_section_order")
        internal val KEY_HIDDEN_HOME_SECTIONS = stringSetPreferencesKey("hidden_home_sections")
        internal val KEY_PLUGIN_HOME_SECTION_ORDERS = stringPreferencesKey("plugin_home_section_orders_json")
        internal val KEY_CLOUD_QUEUE_SYNC_ENABLED = booleanPreferencesKey("cloud_queue_sync_enabled")
        internal val KEY_CLOUD_QUEUE_AUTO_RESUME_ENABLED = booleanPreferencesKey("cloud_queue_auto_resume_enabled")
        internal val KEY_PREDICTIVE_BACK_ENABLED = booleanPreferencesKey("predictive_back_enabled")
        internal val KEY_PINNED_BOTTOM_BAR_TABS = stringPreferencesKey("pinned_bottom_bar_tabs")
        internal val KEY_INCLUDE_PRERELEASE_UPDATES = booleanPreferencesKey("include_prerelease_updates")
        internal val KEY_ARTIST_PAGE_STYLE = stringPreferencesKey("artist_page_style")
        private val KEY_RECENT_SEARCHES = stringPreferencesKey("recent_searches")
        private val KEY_CUSTOM_FONT_PATH = stringPreferencesKey("custom_font_path")
        private val KEY_CUSTOM_AVATAR_PATH = stringPreferencesKey("custom_avatar_path")
        private val KEY_CUSTOM_PLAYLIST_COVERS = stringPreferencesKey("custom_playlist_covers_json")
        private val KEY_CUSTOM_ARTIST_IMAGES = stringPreferencesKey("custom_artist_images_json")
        private val KEY_CUSTOM_FONT_NAME = stringPreferencesKey("custom_font_name")
        internal val KEY_IMAGE_CACHE_LIMIT_MB = intPreferencesKey("image_cache_limit_mb")
        internal val KEY_OTHER_CACHE_LIMIT_MB = intPreferencesKey("other_cache_limit_mb")
        internal val KEY_CACHE_REFRESH_PRESET = stringPreferencesKey("cache_refresh_preset")
        internal const val SHARED_PREFS_KEY_CACHE_REFRESH_PRESET = "cache_refresh_preset"
        internal const val APP_LANGUAGE_PREFS_NAME = "am_app_language_prefs"
        internal const val SHARED_PREFS_KEY_APP_LANGUAGE = "app_language"
        internal const val PREDICTIVE_BACK_PREFS_NAME = "am_predictive_back_prefs"
        internal const val SHARED_PREFS_KEY_PREDICTIVE_BACK_ENABLED = "predictive_back_enabled"
        private const val SEARCH_SEPARATOR = "\u001F"
        private const val CATEGORY_ORDER_SEPARATOR = ","
        private const val MAX_RECENT_SEARCHES = 10

        fun syncRuntimePolicyFromSharedPrefs(context: Context) {
            CacheRuntimePolicy.otherCacheLimitMb = AmImageLoaderFactory.readPersistedQuotaMb(context)
            CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.fromNameOrDefault(
                readPersistedCacheRefreshPresetName(context),
            )
        }

        internal fun readPersistedCacheRefreshPresetName(context: Context): String? =
            context.getSharedPreferences(AmImageLoaderFactory.IMAGE_CACHE_PREFS_NAME, Context.MODE_PRIVATE)
                .getString(SHARED_PREFS_KEY_CACHE_REFRESH_PRESET, null)

        internal fun persistCacheRefreshPreset(context: Context, preset: CacheRefreshPreset) {
            context.getSharedPreferences(AmImageLoaderFactory.IMAGE_CACHE_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(SHARED_PREFS_KEY_CACHE_REFRESH_PRESET, preset.name)
                .apply()
        }

        internal fun readPersistedAppLanguageOrNull(context: Context): AppLanguagePreference? {
            val raw = context.getSharedPreferences(APP_LANGUAGE_PREFS_NAME, Context.MODE_PRIVATE)
                .getString(SHARED_PREFS_KEY_APP_LANGUAGE, null)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
            return AppLanguagePreference.fromWireKey(raw)
        }

        internal fun persistAppLanguage(context: Context, language: AppLanguagePreference) {
            context.getSharedPreferences(APP_LANGUAGE_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(SHARED_PREFS_KEY_APP_LANGUAGE, language.wireKey)
                .apply()
        }

        fun readPersistedPredictiveBackEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREDICTIVE_BACK_PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(
                    SHARED_PREFS_KEY_PREDICTIVE_BACK_ENABLED,
                    AppUiPrefsSnapshot.DEFAULT_PREDICTIVE_BACK_ENABLED,
                )

        internal fun persistPredictiveBackEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREDICTIVE_BACK_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(SHARED_PREFS_KEY_PREDICTIVE_BACK_ENABLED, enabled)
                .apply()
        }
    }
}
