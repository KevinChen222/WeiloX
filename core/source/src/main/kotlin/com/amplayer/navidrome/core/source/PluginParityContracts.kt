package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Song
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.serialization.Serializable

/**
 * Intent for a resolved audio stream request so plugins can choose between streaming
 * transcode profiles and full-file offline download endpoints.
 */
enum class StreamPurpose(val wireKey: String) {
    PLAY("play"),
    DOWNLOAD("download"),
    ;

    companion object {
        fun fromWireKey(raw: String?): StreamPurpose? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "play", "stream", "playback" -> PLAY
            "download", "offline" -> DOWNLOAD
            else -> null
        }
    }
}

/**
 * Host-observed network transport class forwarded inside [StreamResolutionHints].
 */
enum class StreamNetworkType(val wireKey: String) {
    WIFI("wifi"),
    CELLULAR("cellular"),
    VPN("vpn"),
    ETHERNET("ethernet"),
    UNKNOWN("unknown"),
    ;

    companion object {
        fun fromWireKey(raw: String?): StreamNetworkType = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "wifi", "wlan" -> WIFI
            "cellular", "mobile", "4g", "5g" -> CELLULAR
            "vpn" -> VPN
            "ethernet", "lan" -> ETHERNET
            else -> UNKNOWN
        }
    }
}

/**
 * Requested server-side transcoding preference forwarded to `getMediaSource`.
 */
@Serializable
data class StreamTranscodeHint(
    val format: String = "raw",
    val maxBitRateKbps: Int = 0,
    val isOriginalStream: Boolean = format.equals("raw", ignoreCase = true) && maxBitRateKbps <= 0,
)

/**
 * Ordered secondary failover stream candidate paired with an endpoint identifier and headers.
 */
data class ResolvedStreamCandidate(
    val uri: String,
    val endpointId: String? = null,
    val headers: Map<String, String> = emptyMap(),
) {
    init {
        require(uri.isNotBlank()) { "ResolvedStreamCandidate uri must not be blank" }
    }
}

/**
 * Single play/submission entry sent to a source's `scrobble` hook.
 */
data class PluginScrobbleItem(
    val song: Song,
    val playedAtEpochMs: Long? = null,
)

/**
 * Scrobble / now-playing batch request forwarded to [MusicScrobbleSource.scrobble].
 */
data class PluginScrobbleRequest(
    val items: List<PluginScrobbleItem>,
    val submission: Boolean = true,
) {
    init {
        require(items.isNotEmpty()) { "PluginScrobbleRequest items must not be empty" }
    }
}

/**
 * Filter parameters for [MusicRadioDiscoverySource.getRandomSongs].
 */
data class PluginRandomSongsRequest(
    val size: Int = 20,
    val genre: String? = null,
    val musicFolderId: String? = null,
) {
    val clampedSize: Int get() = size.coerceIn(1, 500)
}

/**
 * Partial metadata update applied by [MusicPlaylistWriteSource.updatePlaylistMetadata].
 */
data class PluginPlaylistMetadataPatch(
    val title: String? = null,
    val description: String? = null,
    val isPrivate: Boolean? = null,
) {
    val isEmpty: Boolean
        get() = title == null && description == null && isPrivate == null
}

/**
 * Options for atomic full-playlist track replacement via [MusicPlaylistWriteSource.replacePlaylistTracks].
 */
data class PluginPlaylistReplaceRequest(
    val name: String? = null,
    val isPrivate: Boolean? = null,
    val enforcePrivateLock: Boolean = false,
)

/**
 * Optional creation options passed to `getShareLink` for multi-item shares, descriptions, and expiry.
 */
data class PluginShareCreateOptions(
    val ids: List<String> = emptyList(),
    val description: String? = null,
    val expiresEpochMs: Long? = null,
)

/**
 * Active remote share record returned by [MusicShareManagementSource.listShares].
 */
data class PluginShareRecord(
    val id: String,
    val url: String,
    val description: String? = null,
    val username: String? = null,
    val createdAtEpochMs: Long? = null,
    val expiresAtEpochMs: Long? = null,
    val lastVisitedAtEpochMs: Long? = null,
    val visitCount: Int = 0,
    val entries: ImmutableList<Song> = persistentListOf(),
)
