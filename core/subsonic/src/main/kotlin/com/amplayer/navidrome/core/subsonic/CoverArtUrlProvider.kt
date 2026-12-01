package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile

/**
 * Generates freshly authenticated URLs for Subsonic binary endpoints (`getCoverArt`, `stream`,
 * `download`) using the server's currently preferred endpoint (respecting LAN -> WAN failover
 * and subpath).
 */
interface CoverArtUrlProvider {
    suspend fun buildCoverArtUrl(
        serverId: ServerId,
        coverArtId: String,
        sizePx: Int? = null,
    ): String?

    suspend fun buildStreamUrl(
        serverId: ServerId,
        songId: String,
        transcodeProfile: TranscodeProfile = TranscodeProfile.WiFiDefault,
        timeOffsetSec: Int? = null,
        estimateContentLength: Boolean = transcodeProfile.estimateContentLength,
    ): String?

    suspend fun buildDownloadUrl(
        serverId: ServerId,
        songId: String,
    ): String? = null
}
