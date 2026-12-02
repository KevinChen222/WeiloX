package com.amplayer.navidrome.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.amplayer.navidrome.core.designsystem.cover.AmImageLoaderFactory
import com.amplayer.navidrome.core.liquidglass.tuning.BottomBarBlurDefaults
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

enum class LibraryCategoryKey(
    val label: String,
    val glyph: String,
) {
    PLAYLISTS("播放列表", "♫"),
    ARTISTS("艺人", "♪"),
    ALBUMS("专辑", "◉"),
    GENRES("流派", "◈"),
    STARRED("红心挚爱", "♥"),
    MUSIC_FOLDERS("音乐文件夹", "▤"),
}

data class AppUiPrefsSnapshot(
    val themeModeName: String = DEFAULT_THEME_MODE_NAME,
    val glassTierName: String = DEFAULT_GLASS_TIER_NAME,
    val hiddenLibraryCategories: ImmutableSet<LibraryCategoryKey> = emptySet<LibraryCategoryKey>().toImmutableSet(),
    val recentSearches: ImmutableList<String> = persistentListOf(),
    val bottomBarBlurRadiusDp: Float = DEFAULT_BOTTOM_BAR_BLUR_RADIUS_DP,
    val customFontPath: String? = null,
    val customFontName: String? = null,
    val imageCacheLimitMb: Int = DEFAULT_IMAGE_CACHE_LIMIT_MB,
    val customAvatarPath: String? = null,
    val customPlaylistCovers: ImmutableMap<String, String> = persistentMapOf(),
    val customArtistImages: ImmutableMap<String, String> = persistentMapOf(),
) {
    val customArtworkState: CustomArtworkState
        get() = CustomArtworkState(
            playlistCovers = customPlaylistCovers,
            artistImages = customArtistImages,
        )
    val visibleLibraryCategories: ImmutableList<LibraryCategoryKey>
        get() = LibraryCategoryKey.entries
            .filterNot { it in hiddenLibraryCategories }
            .toImmutableList()

    companion object {
        const val DEFAULT_THEME_MODE_NAME = "SYSTEM"
        const val DEFAULT_GLASS_TIER_NAME = "ULTRA_LIQUID_GLASS"
        const val DEFAULT_BOTTOM_BAR_BLUR_RADIUS_DP = BottomBarBlurDefaults.DEFAULT_RADIUS_DP
        const val MIN_BOTTOM_BAR_BLUR_RADIUS_DP = BottomBarBlurDefaults.MIN_RADIUS_DP
        const val MAX_BOTTOM_BAR_BLUR_RADIUS_DP = BottomBarBlurDefaults.MAX_RADIUS_DP
        const val DEFAULT_IMAGE_CACHE_LIMIT_MB = AmImageLoaderFactory.DEFAULT_DISK_CACHE_QUOTA_MB
        const val MIN_IMAGE_CACHE_LIMIT_MB = AmImageLoaderFactory.MIN_DISK_CACHE_QUOTA_MB
        const val MAX_IMAGE_CACHE_LIMIT_MB = AmImageLoaderFactory.MAX_DISK_CACHE_QUOTA_MB

        fun clampImageCacheLimitMb(limitMb: Int): Int =
            AmImageLoaderFactory.clampQuotaMb(limitMb)

        fun clampBottomBarBlurRadiusDp(radiusDp: Float): Float =
            BottomBarBlurDefaults.clampRadiusDp(radiusDp)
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

    val preferences: Flow<AppUiPrefsSnapshot> = dataStore.data
        .catch { cause ->
            if (cause is IOException) emit(emptyPreferences()) else throw cause
        }
        .map { prefs ->
            val themeName = prefs[KEY_THEME_MODE] ?: AppUiPrefsSnapshot.DEFAULT_THEME_MODE_NAME
            // Always resolve to the single unified Liquid Glass engine (API 29-32 fallback stays internal).
            val glassTierName = AppUiPrefsSnapshot.DEFAULT_GLASS_TIER_NAME
            val hiddenNames = prefs[KEY_HIDDEN_LIBRARY_CATEGORIES].orEmpty()
            val hiddenKeys = hiddenNames.mapNotNull { name ->
                runCatching { LibraryCategoryKey.valueOf(name) }.getOrNull()
            }.toImmutableSet()
            val searches = (prefs[KEY_RECENT_SEARCHES] ?: "")
                .split(SEARCH_SEPARATOR)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toImmutableList()
            val bottomBarBlurRadiusDp = AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(
                prefs[KEY_BOTTOM_BAR_BLUR_RADIUS_DP]
                    ?: AppUiPrefsSnapshot.DEFAULT_BOTTOM_BAR_BLUR_RADIUS_DP,
            )
            val customFontPath = prefs[KEY_CUSTOM_FONT_PATH]?.takeIf { it.isNotBlank() }
            val customFontName = prefs[KEY_CUSTOM_FONT_NAME]?.takeIf { it.isNotBlank() }
            val imageCacheLimitMb = AppUiPrefsSnapshot.clampImageCacheLimitMb(
                prefs[KEY_IMAGE_CACHE_LIMIT_MB]
                    ?: context?.let { AmImageLoaderFactory.readPersistedQuotaMb(it) }
                    ?: AppUiPrefsSnapshot.DEFAULT_IMAGE_CACHE_LIMIT_MB,
            )

            AppUiPrefsSnapshot(
                themeModeName = themeName,
                glassTierName = glassTierName,
                hiddenLibraryCategories = hiddenKeys,
                recentSearches = searches,
                bottomBarBlurRadiusDp = bottomBarBlurRadiusDp,
                customFontPath = customFontPath,
                customFontName = customFontName,
                customAvatarPath = prefs[KEY_CUSTOM_AVATAR_PATH]?.takeIf { it.isNotBlank() },
                customPlaylistCovers = CustomArtworkMapCodec.decode(prefs[KEY_CUSTOM_PLAYLIST_COVERS]),
                customArtistImages = CustomArtworkMapCodec.decode(prefs[KEY_CUSTOM_ARTIST_IMAGES]),
                imageCacheLimitMb = imageCacheLimitMb,
            )
        }

    suspend fun setThemeModeName(name: String) {
        dataStore.edit { prefs ->
            prefs[KEY_THEME_MODE] = name
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun setGlassTierName(name: String) {
        dataStore.edit { prefs ->
            prefs[KEY_GLASS_TIER] = AppUiPrefsSnapshot.DEFAULT_GLASS_TIER_NAME
        }
    }

    suspend fun setBottomBarBlurRadiusDp(radiusDp: Float) {
        val clamped = AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(radiusDp)
        dataStore.edit { prefs ->
            prefs[KEY_BOTTOM_BAR_BLUR_RADIUS_DP] = clamped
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

    suspend fun setImageCacheLimitMb(limitMb: Int) {
        val clamped = AppUiPrefsSnapshot.clampImageCacheLimitMb(limitMb)
        dataStore.edit { prefs ->
            prefs[KEY_IMAGE_CACHE_LIMIT_MB] = clamped
        }
        val appContext = context ?: return
        withContext(Dispatchers.IO) {
            AmImageLoaderFactory.persistQuotaMb(appContext, clamped)
            AmImageLoaderFactory.trimDiskCacheToQuota(appContext, clamped)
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

    private companion object {
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        val KEY_GLASS_TIER = stringPreferencesKey("glass_tier")
        val KEY_HIDDEN_LIBRARY_CATEGORIES = stringSetPreferencesKey("hidden_library_categories")
        val KEY_RECENT_SEARCHES = stringPreferencesKey("recent_searches")
        val KEY_BOTTOM_BAR_BLUR_RADIUS_DP = floatPreferencesKey("bottom_bar_blur_radius_dp")
        val KEY_CUSTOM_FONT_PATH = stringPreferencesKey("custom_font_path")
        val KEY_CUSTOM_AVATAR_PATH = stringPreferencesKey("custom_avatar_path")
        val KEY_CUSTOM_PLAYLIST_COVERS = stringPreferencesKey("custom_playlist_covers_json")
        val KEY_CUSTOM_ARTIST_IMAGES = stringPreferencesKey("custom_artist_images_json")
        val KEY_CUSTOM_FONT_NAME = stringPreferencesKey("custom_font_name")
        val KEY_IMAGE_CACHE_LIMIT_MB = intPreferencesKey("image_cache_limit_mb")
        const val SEARCH_SEPARATOR = "\u001F"
        const val MAX_RECENT_SEARCHES = 10
    }
}
