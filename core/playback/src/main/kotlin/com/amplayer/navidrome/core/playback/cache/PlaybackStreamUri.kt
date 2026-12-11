package com.amplayer.navidrome.core.playback.cache

import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.source.AudioQualityTier
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Maps a network [TranscodeProfile] into a plugin [AudioQualityTier] so plugin playback,
 * preloading, and cache keys follow the active quality preference.
 */
fun TranscodeProfile.toPluginQualityTier(): AudioQualityTier = when {
    isOriginalStream || (format.isLossless && maxBitRateKbps == 0) -> AudioQualityTier.LOSSLESS
    maxBitRateKbps >= 256 -> AudioQualityTier.HIGH
    maxBitRateKbps >= 128 -> AudioQualityTier.STANDARD
    maxBitRateKbps > 0 -> AudioQualityTier.LOW
    else -> AudioQualityTier.HIGH
}

/**
 * Logical, credential-free stream descriptor encoded into internal Media3 `amplayer://stream` URIs.
 *
 * Separating logical track identity from ephemeral Subsonic auth parameters (`s`, `t`, `apiKey`)
 * and short-lived plugin stream URLs allows `SimpleCache` to compute stable cache keys while
 * [StreamResolvingDataSourceFactory] mints fresh URLs lazily on cache misses.
 */
data class PlaybackStreamRequest(
    val serverId: ServerId,
    val songId: String,
    val transcodeProfile: TranscodeProfile = TranscodeProfile.WiFiDefault,
    val timeOffsetSec: Int? = null,
    val estimateContentLength: Boolean = transcodeProfile.estimateContentLength,
    val durationMs: Long = 0L,
    val qualityTier: AudioQualityTier? = null,
) {
    val isOffsetStream: Boolean
        get() = (timeOffsetSec ?: 0) > 0

    val effectiveQualityTier: AudioQualityTier
        get() = qualityTier ?: transcodeProfile.toPluginQualityTier()

    val cacheKey: String
        get() = AudioCacheKeyFactory.createKey(
            serverId = serverId,
            songId = songId,
            profile = transcodeProfile,
            qualityTier = qualityTier,
        )
}

/**
 * Pure-Kotlin URI codec for internal `amplayer://stream` descriptors (JVM unit-test safe).
 */
object PlaybackStreamUri {
    const val SCHEME: String = "amplayer"
    const val HOST: String = "stream"

    private const val PARAM_SERVER_ID = "serverId"
    private const val PARAM_SONG_ID = "songId"
    private const val PARAM_FORMAT = "format"
    private const val PARAM_MAX_BITRATE = "maxBitRate"
    private const val PARAM_TIME_OFFSET = "timeOffset"
    private const val PARAM_ESTIMATE_LENGTH = "estimateContentLength"
    private const val PARAM_DURATION_MS = "durationMs"
    private const val PARAM_QUALITY_TIER = "qualityTier"

    fun encode(request: PlaybackStreamRequest): String {
        val params = buildList {
            add(PARAM_SERVER_ID to request.serverId.value)
            add(PARAM_SONG_ID to request.songId)
            add(PARAM_FORMAT to request.transcodeProfile.format.apiFormatParam.ifEmpty { AudioFormat.RAW.apiFormatParam })
            add(PARAM_MAX_BITRATE to request.transcodeProfile.maxBitRateKbps.toString())
            if (request.estimateContentLength) {
                add(PARAM_ESTIMATE_LENGTH to "true")
            }
            val offset = request.timeOffsetSec
            if (offset != null && offset > 0) {
                add(PARAM_TIME_OFFSET to offset.toString())
            }
            if (request.durationMs > 0L) {
                add(PARAM_DURATION_MS to request.durationMs.toString())
            }
            request.qualityTier?.let { tier ->
                add(PARAM_QUALITY_TIER to tier.wireKey)
            }
        }
        val query = params.joinToString("&") { (key, value) ->
            "${encodePart(key)}=${encodePart(value)}"
        }
        return "$SCHEME://$HOST?$query"
    }

    fun decode(uriString: String): PlaybackStreamRequest? {
        val uri = runCatching { URI(uriString) }.getOrNull() ?: return null
        if (!uri.scheme.equals(SCHEME, ignoreCase = true) || !uri.host.equals(HOST, ignoreCase = true)) {
            return null
        }
        val params = parseQueryParams(uri.rawQuery)
        val rawServerId = params[PARAM_SERVER_ID]?.takeIf { it.isNotBlank() } ?: return null
        val songId = params[PARAM_SONG_ID]?.takeIf { it.isNotBlank() } ?: return null
        val formatParam = params[PARAM_FORMAT].orEmpty()
        val format = AudioFormat.entries.firstOrNull {
            it.apiFormatParam.equals(formatParam, ignoreCase = true)
        } ?: AudioFormat.RAW
        val maxBitRate = params[PARAM_MAX_BITRATE]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val estimateLength = params[PARAM_ESTIMATE_LENGTH]?.toBooleanStrictOrNull() ?: false
        val timeOffsetSec = params[PARAM_TIME_OFFSET]?.toIntOrNull()?.takeIf { it > 0 }
        val durationMs = params[PARAM_DURATION_MS]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val qualityTier = AudioQualityTier.fromWireKey(params[PARAM_QUALITY_TIER])

        return PlaybackStreamRequest(
            serverId = ServerId(rawServerId),
            songId = songId,
            transcodeProfile = TranscodeProfile(
                format = format,
                maxBitRateKbps = maxBitRate,
            ),
            timeOffsetSec = timeOffsetSec,
            estimateContentLength = estimateLength,
            durationMs = durationMs,
            qualityTier = qualityTier,
        )
    }

    internal fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        rawQuery.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val eqIndex = pair.indexOf('=')
            val key = if (eqIndex >= 0) decodePart(pair.substring(0, eqIndex)) else decodePart(pair)
            val value = if (eqIndex >= 0) decodePart(pair.substring(eqIndex + 1)) else ""
            if (key.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }

    private fun encodePart(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun decodePart(value: String): String =
        URLDecoder.decode(value, StandardCharsets.UTF_8.name())
}
