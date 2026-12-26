package com.amplayer.navidrome.ui.common

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.AudioOutputDeviceMode
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.LocalDirectorySortOrder
import com.amplayer.navidrome.core.model.OtherCacheCategory
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import com.amplayer.navidrome.core.source.AudioQualityTier
import kotlin.math.max

private const val TTL_MINUTE_MS: Long = 60_000L
private const val TTL_HOUR_MS: Long = 60L * TTL_MINUTE_MS
private const val TTL_DAY_MS: Long = 24L * TTL_HOUR_MS

@StringRes
fun CacheRefreshPreset.labelRes(): Int = when (this) {
    CacheRefreshPreset.FAST -> R.string.model_cache_preset_fast
    CacheRefreshPreset.STANDARD -> R.string.model_cache_preset_standard
    CacheRefreshPreset.DATA_SAVER -> R.string.model_cache_preset_data_saver
}

@StringRes
fun CacheRefreshPreset.descriptionRes(): Int = when (this) {
    CacheRefreshPreset.FAST -> R.string.model_cache_preset_fast_desc
    CacheRefreshPreset.STANDARD -> R.string.model_cache_preset_standard_desc
    CacheRefreshPreset.DATA_SAVER -> R.string.model_cache_preset_data_saver_desc
}

@StringRes
fun OtherCacheCategory.labelRes(): Int = when (this) {
    OtherCacheCategory.ARTWORK -> R.string.model_other_cache_artwork
    OtherCacheCategory.METADATA -> R.string.model_other_cache_metadata
    OtherCacheCategory.LYRICS -> R.string.model_other_cache_lyrics
    OtherCacheCategory.PROBE -> R.string.model_other_cache_probe
}

@StringRes
fun CacheResourceKind.labelRes(): Int = when (this) {
    CacheResourceKind.HOME_DYNAMIC_FEED -> R.string.model_cache_kind_home_dynamic_feed
    CacheResourceKind.FAVORITES_AND_PLAYLISTS -> R.string.model_cache_kind_favorites_and_playlists
    CacheResourceKind.CATALOG_PAGED_LIST -> R.string.model_cache_kind_catalog_paged_list
    CacheResourceKind.ARTIST_ALBUMS -> R.string.model_cache_kind_artist_albums
    CacheResourceKind.ALBUM_TRACKS -> R.string.model_cache_kind_album_tracks
    CacheResourceKind.STATIC_DETAILS -> R.string.model_cache_kind_static_details
    CacheResourceKind.REMOTE_ARTWORK -> R.string.model_cache_kind_remote_artwork
    CacheResourceKind.REMOTE_LYRICS -> R.string.model_cache_kind_remote_lyrics
    CacheResourceKind.REMOTE_LYRICS_MISSING -> R.string.model_cache_kind_remote_lyrics_missing
    CacheResourceKind.REMOTE_TRACK_PROBE -> R.string.model_cache_kind_remote_track_probe
    CacheResourceKind.REMOTE_TRACK_PROBE_UNSUPPORTED -> R.string.model_cache_kind_remote_track_probe_unsupported
    CacheResourceKind.SEARCH_SNAPSHOT -> R.string.model_cache_kind_search_snapshot
    CacheResourceKind.SERVER_CAPABILITIES -> R.string.model_cache_kind_server_capabilities
}

@StringRes
fun CacheResourceKind.triggerDescriptionRes(): Int = when (this) {
    CacheResourceKind.HOME_DYNAMIC_FEED -> R.string.model_cache_kind_home_dynamic_feed_trigger
    CacheResourceKind.FAVORITES_AND_PLAYLISTS -> R.string.model_cache_kind_favorites_and_playlists_trigger
    CacheResourceKind.CATALOG_PAGED_LIST -> R.string.model_cache_kind_catalog_paged_list_trigger
    CacheResourceKind.ARTIST_ALBUMS -> R.string.model_cache_kind_artist_albums_trigger
    CacheResourceKind.ALBUM_TRACKS -> R.string.model_cache_kind_album_tracks_trigger
    CacheResourceKind.STATIC_DETAILS -> R.string.model_cache_kind_static_details_trigger
    CacheResourceKind.REMOTE_ARTWORK -> R.string.model_cache_kind_remote_artwork_trigger
    CacheResourceKind.REMOTE_LYRICS -> R.string.model_cache_kind_remote_lyrics_trigger
    CacheResourceKind.REMOTE_LYRICS_MISSING -> R.string.model_cache_kind_remote_lyrics_missing_trigger
    CacheResourceKind.REMOTE_TRACK_PROBE -> R.string.model_cache_kind_remote_track_probe_trigger
    CacheResourceKind.REMOTE_TRACK_PROBE_UNSUPPORTED -> R.string.model_cache_kind_remote_track_probe_unsupported_trigger
    CacheResourceKind.SEARCH_SNAPSHOT -> R.string.model_cache_kind_search_snapshot_trigger
    CacheResourceKind.SERVER_CAPABILITIES -> R.string.model_cache_kind_server_capabilities_trigger
}

fun formatLocalizedCacheTtlDuration(context: Context, durationMs: Long): String {
    if (durationMs <= 0L) return context.getString(R.string.model_cache_ttl_immediate)
    return when {
        durationMs >= 2 * TTL_DAY_MS && durationMs % TTL_DAY_MS == 0L ->
            context.getString(R.string.model_cache_ttl_days, durationMs / TTL_DAY_MS)
        durationMs % TTL_HOUR_MS == 0L ->
            context.getString(R.string.model_cache_ttl_hours, durationMs / TTL_HOUR_MS)
        durationMs >= TTL_MINUTE_MS ->
            context.getString(R.string.model_cache_ttl_minutes, durationMs / TTL_MINUTE_MS)
        else ->
            context.getString(R.string.model_cache_ttl_seconds, max(1L, durationMs / 1_000L))
    }
}

fun CacheResourceKind.formattedTtl(context: Context, preset: CacheRefreshPreset): String =
    formatLocalizedCacheTtlDuration(context, ttlMs(preset))

@Composable
fun CacheResourceKind.localizedFormattedTtl(preset: CacheRefreshPreset): String =
    formattedTtl(LocalContext.current, preset)

@StringRes
fun LibraryAlbumSortOrder.labelRes(): Int = when (this) {
    LibraryAlbumSortOrder.RECENTLY_ADDED -> R.string.model_library_album_sort_recently_added
    LibraryAlbumSortOrder.RELEASE_YEAR_DESC,
    LibraryAlbumSortOrder.RELEASE_YEAR_ASC,
    -> R.string.model_library_album_sort_release_year
    LibraryAlbumSortOrder.ALPHABETICAL_BY_NAME -> R.string.model_library_album_sort_alpha
    LibraryAlbumSortOrder.FREQUENT -> R.string.model_library_album_sort_frequent
    LibraryAlbumSortOrder.RECENT -> R.string.model_library_album_sort_recent
    LibraryAlbumSortOrder.STARRED -> R.string.model_library_album_sort_starred
    LibraryAlbumSortOrder.RANDOM -> R.string.model_library_album_sort_random
}

@StringRes
fun LibraryAlbumSortOrder.pillLabelRes(selected: Boolean): Int = when (this) {
    LibraryAlbumSortOrder.RELEASE_YEAR_DESC ->
        if (selected) R.string.model_library_album_sort_release_year_desc else labelRes()
    LibraryAlbumSortOrder.RELEASE_YEAR_ASC ->
        if (selected) R.string.model_library_album_sort_release_year_asc else labelRes()
    else -> labelRes()
}

@StringRes
fun ArtistAlbumSortOrder.labelRes(): Int = when (this) {
    ArtistAlbumSortOrder.RELEASE_YEAR_DESC -> R.string.model_artist_album_sort_release_year_desc
    ArtistAlbumSortOrder.RELEASE_YEAR_ASC -> R.string.model_artist_album_sort_release_year_asc
    ArtistAlbumSortOrder.TITLE_ASC -> R.string.model_artist_album_sort_title_asc
    ArtistAlbumSortOrder.RECENTLY_ADDED -> R.string.model_artist_album_sort_recently_added
    ArtistAlbumSortOrder.SONG_COUNT_DESC -> R.string.model_artist_album_sort_song_count_desc
}

@StringRes
fun ArtistAlbumSortOrder.compactLabelRes(): Int = when (this) {
    ArtistAlbumSortOrder.RELEASE_YEAR_DESC -> R.string.model_artist_album_sort_release_year_desc_compact
    ArtistAlbumSortOrder.RELEASE_YEAR_ASC -> R.string.model_artist_album_sort_release_year_asc_compact
    ArtistAlbumSortOrder.TITLE_ASC -> R.string.model_artist_album_sort_title_asc_compact
    ArtistAlbumSortOrder.RECENTLY_ADDED -> R.string.model_artist_album_sort_recently_added
    ArtistAlbumSortOrder.SONG_COUNT_DESC -> R.string.model_artist_album_sort_song_count_desc
}

@StringRes
fun LocalDirectorySortOrder.labelRes(): Int = when (this) {
    LocalDirectorySortOrder.TRACK_NUMBER -> R.string.model_local_dir_sort_track_number
    LocalDirectorySortOrder.FILE_NAME -> R.string.model_local_dir_sort_file_name
    LocalDirectorySortOrder.TITLE -> R.string.model_local_dir_sort_title
}

@StringRes
fun LibrarySongSortOrder.labelRes(): Int = when (this) {
    LibrarySongSortOrder.TITLE_ASC -> R.string.model_library_song_sort_title_asc
    LibrarySongSortOrder.ARTIST_ASC -> R.string.model_library_song_sort_artist_asc
    LibrarySongSortOrder.RECENTLY_ADDED -> R.string.model_library_song_sort_recently_added
    LibrarySongSortOrder.RELEASE_YEAR_DESC -> R.string.model_library_song_sort_release_year_desc
    LibrarySongSortOrder.DURATION_DESC -> R.string.model_library_song_sort_duration_desc
}

@StringRes
fun LibrarySongSortOrder.compactLabelRes(): Int = labelRes()

@StringRes
fun AudioOutputBackendPreference.labelRes(): Int = when (this) {
    AudioOutputBackendPreference.AUTO -> R.string.model_audio_backend_auto
    AudioOutputBackendPreference.AAUDIO_LOW_LATENCY -> R.string.model_audio_backend_aaudio_low_latency
    AudioOutputBackendPreference.ANDROID14_BIT_PERFECT -> R.string.model_audio_backend_android14_bit_perfect
    AudioOutputBackendPreference.AUDIOTRACK_STANDARD -> R.string.model_audio_backend_audiotrack_standard
}

@StringRes
fun AudioBufferProfile.labelRes(): Int = when (this) {
    AudioBufferProfile.STANDARD -> R.string.model_audio_buffer_standard
    AudioBufferProfile.HIRES_RESILIENT -> R.string.model_audio_buffer_hires_resilient
}

@StringRes
fun AudioDeviceCategory.labelRes(): Int = when (this) {
    AudioDeviceCategory.SPEAKER -> R.string.model_audio_device_speaker
    AudioDeviceCategory.WIRED -> R.string.model_audio_device_wired
    AudioDeviceCategory.USB_DAC -> R.string.model_audio_device_usb_dac
    AudioDeviceCategory.BLUETOOTH -> R.string.model_audio_device_bluetooth
    AudioDeviceCategory.OTHER -> R.string.model_audio_device_other
}

@StringRes
fun DsdOutputMode.labelRes(): Int = when (this) {
    DsdOutputMode.AUTO -> R.string.model_dsd_output_auto
    DsdOutputMode.PREFER_NATIVE_DSD -> R.string.model_dsd_output_prefer_native
    DsdOutputMode.PREFER_DOP -> R.string.model_dsd_output_prefer_dop
    DsdOutputMode.ALWAYS_PCM -> R.string.model_dsd_output_always_pcm
}

@StringRes
fun AudioOutputDeviceMode.labelRes(): Int = when (this) {
    AudioOutputDeviceMode.SYSTEM -> R.string.model_output_device_system
    AudioOutputDeviceMode.USB_EXCLUSIVE -> R.string.model_output_device_usb_exclusive
}

@StringRes
fun UsbExclusiveConnectionState.labelRes(): Int = when (this) {
    UsbExclusiveConnectionState.DISABLED -> R.string.usb_state_disabled
    UsbExclusiveConnectionState.PERMISSION_REQUIRED -> R.string.usb_state_permission_required
    UsbExclusiveConnectionState.AUTHORIZED -> R.string.usb_state_authorized
    UsbExclusiveConnectionState.CONNECTED -> R.string.usb_state_connected
    UsbExclusiveConnectionState.PLAYING -> R.string.usb_state_playing
    UsbExclusiveConnectionState.BUSY_BY_OTHER_APP -> R.string.usb_state_busy
    UsbExclusiveConnectionState.ERROR -> R.string.usb_state_error
    UsbExclusiveConnectionState.RELEASED -> R.string.usb_state_released
}

@StringRes
fun EndpointNetworkScope.labelRes(): Int = when (this) {
    EndpointNetworkScope.ANY -> R.string.model_endpoint_scope_any
    EndpointNetworkScope.WIFI_OR_LAN -> R.string.model_endpoint_scope_wifi_or_lan
    EndpointNetworkScope.CELLULAR -> R.string.model_endpoint_scope_cellular
    EndpointNetworkScope.VPN -> R.string.model_endpoint_scope_vpn
}

@StringRes
fun EndpointRouteMode.labelRes(): Int = when (this) {
    EndpointRouteMode.AUTO -> R.string.model_endpoint_route_auto
    EndpointRouteMode.PREFER_PINNED -> R.string.model_endpoint_route_prefer_pinned
    EndpointRouteMode.LOCK_PINNED -> R.string.model_endpoint_route_lock_pinned
}

@StringRes
fun AudioQualityTier.labelRes(): Int = when (this) {
    AudioQualityTier.LOW -> R.string.model_quality_tier_low
    AudioQualityTier.STANDARD -> R.string.model_quality_tier_standard
    AudioQualityTier.HIGH -> R.string.model_quality_tier_high
    AudioQualityTier.LOSSLESS -> R.string.model_quality_tier_lossless
    AudioQualityTier.HI_RES -> R.string.model_quality_tier_hires
}

@StringRes
fun AudioQualityTier.subtitleRes(): Int = when (this) {
    AudioQualityTier.LOW -> R.string.model_quality_tier_low_subtitle
    AudioQualityTier.STANDARD -> R.string.model_quality_tier_standard_subtitle
    AudioQualityTier.HIGH -> R.string.model_quality_tier_high_subtitle
    AudioQualityTier.LOSSLESS -> R.string.model_quality_tier_lossless_subtitle
    AudioQualityTier.HI_RES -> R.string.model_quality_tier_hires_subtitle
}
