package com.amplayer.navidrome.core.playback.cache

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheKeyFactory
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.source.AudioQualityTier
import java.net.URI

/**
 * Salt- and token-free [CacheKeyFactory] for Media3 `SimpleCache` (M2.3).
 *
 * Produces deterministic keys of the form:
 * `"audio:${serverId}:${songId}:${profile.cacheKeySegment}"`
 *
 * Ephemeral Subsonic auth parameters (`u`, `t`, `s`, `apiKey`, `v`, `c`, `f`) are completely
 * excluded so repeated plays across auth salt rotations hit the local audio cache.
 */
@UnstableApi
class AudioCacheKeyFactory(
    private val defaultServerId: String = DEFAULT_SERVER_ID,
) : CacheKeyFactory {

    override fun buildCacheKey(dataSpec: DataSpec): String {
        val explicitKey = dataSpec.key
        if (!explicitKey.isNullOrBlank()) {
            return explicitKey
        }
        return buildCacheKeyFromUri(
            uriString = dataSpec.uri.toString(),
            fallbackServerId = defaultServerId,
        )
    }

    companion object {
        const val KEY_PREFIX: String = "audio"
        const val DEFAULT_SERVER_ID: String = "default"

        fun createKey(
            serverId: ServerId,
            songId: String,
            profile: TranscodeProfile,
        ): String = createKey(
            serverId = serverId,
            songId = songId,
            profile = profile,
            qualityTier = null,
        )

        fun createKey(
            serverId: ServerId,
            songId: String,
            profile: TranscodeProfile,
            qualityTier: AudioQualityTier?,
        ): String {
            val base = createKey(
                serverId = serverId.value,
                songId = songId,
                cacheKeySegment = profile.cacheKeySegment,
            )
            return if (qualityTier == null) base else "$base:${qualityTier.wireKey}"
        }

        fun createKey(
            serverId: String,
            songId: String,
            cacheKeySegment: String,
        ): String {
            require(serverId.isNotBlank()) { "serverId must not be blank" }
            require(songId.isNotBlank()) { "songId must not be blank" }
            require(cacheKeySegment.isNotBlank()) { "cacheKeySegment must not be blank" }
            return "$KEY_PREFIX:$serverId:$songId:$cacheKeySegment"
        }

        /** Returns the exact `SimpleCache` key prefix matching only entries owned by [serverId]. */
        fun keyPrefixForServer(serverId: ServerId): String = "$KEY_PREFIX:${serverId.value}:"

        /**
         * Extracts the owning [ServerId] from a `SimpleCache` key created by [createKey], handling
         * colon-prefixed `plugin:<id>` and `local:<id>` server IDs as well as Subsonic server IDs
         * (even when `songId` itself contains colons).
         */
        fun extractServerId(cacheKey: String): ServerId? {
            val prefix = "$KEY_PREFIX:"
            if (!cacheKey.startsWith(prefix)) return null
            val rest = cacheKey.substring(prefix.length)
            if (rest.isEmpty()) return null
            val rawServerId = when {
                rest.startsWith(ServerId.PLUGIN_PREFIX) -> {
                    val afterPrefix = rest.substring(ServerId.PLUGIN_PREFIX.length)
                    val nextColon = afterPrefix.indexOf(':')
                    if (nextColon <= 0) return null
                    "${ServerId.PLUGIN_PREFIX}${afterPrefix.substring(0, nextColon)}"
                }
                rest.startsWith(ServerId.LOCAL_PREFIX) -> {
                    val afterPrefix = rest.substring(ServerId.LOCAL_PREFIX.length)
                    val nextColon = afterPrefix.indexOf(':')
                    if (nextColon <= 0) return null
                    "${ServerId.LOCAL_PREFIX}${afterPrefix.substring(0, nextColon)}"
                }
                else -> {
                    val nextColon = rest.indexOf(':')
                    if (nextColon <= 0) return null
                    rest.substring(0, nextColon)
                }
            }
            return rawServerId.takeIf { it.isNotBlank() }?.let(::ServerId)
        }

        /**
         * Derives a stable, salt-free cache key from either an internal `amplayer://stream` URI
         * or a raw Subsonic HTTP `/rest/stream` URL containing ephemeral `s`/`t`/`apiKey` params.
         */
        fun buildCacheKeyFromUri(
            uriString: String,
            fallbackServerId: String = DEFAULT_SERVER_ID,
        ): String {
            PlaybackStreamUri.decode(uriString)?.let { request ->
                return createKey(
                    serverId = request.serverId,
                    songId = request.songId,
                    profile = request.transcodeProfile,
                    qualityTier = request.qualityTier,
                )
            }

            val parsed = runCatching { URI(uriString) }.getOrNull()
                ?: return uriString
            val params = PlaybackStreamUri.parseQueryParams(parsed.rawQuery)
            val songId = params["id"]?.takeIf { it.isNotBlank() }
                ?: params["songId"]?.takeIf { it.isNotBlank() }
                ?: return stripAuthParams(parsed, params)

            val serverId = params["serverId"]?.takeIf { it.isNotBlank() }
                ?: fallbackServerId.ifBlank { parsed.authority ?: DEFAULT_SERVER_ID }
            val formatParam = params["format"]?.trim()?.lowercase().orEmpty()
            val format = AudioFormat.entries.firstOrNull {
                it.apiFormatParam.equals(formatParam, ignoreCase = true)
            } ?: AudioFormat.RAW
            val maxBitRate = params["maxBitRate"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val profile = TranscodeProfile(format = format, maxBitRateKbps = maxBitRate)
            val qualityTier = AudioQualityTier.fromWireKey(params["qualityTier"])

            val base = createKey(
                serverId = serverId,
                songId = songId,
                cacheKeySegment = profile.cacheKeySegment,
            )
            return if (qualityTier == null) base else "$base:${qualityTier.wireKey}"
        }

        private fun stripAuthParams(uri: URI, params: Map<String, String>): String {
            val filtered = params.filterKeys { key -> key !in EPHEMERAL_AUTH_PARAMS }
            val canonicalQuery = filtered.entries
                .sortedBy { it.key }
                .joinToString("&") { "${it.key}=${it.value}" }
            val base = buildString {
                uri.scheme?.let { append(it).append("://") }
                uri.authority?.let { append(it) }
                uri.path?.let { append(it) }
            }
            return if (canonicalQuery.isEmpty()) base else "$base?$canonicalQuery"
        }

        private val EPHEMERAL_AUTH_PARAMS = setOf(
            "u",
            "t",
            "s",
            "p",
            "apiKey",
            "v",
            "c",
            "f",
            "timeOffset",
            "estimateContentLength",
        )
    }
}
