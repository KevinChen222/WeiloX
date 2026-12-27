package com.amplayer.navidrome.core.playback.cache

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheKeyFactory
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/**
 * Signature-stripped [CacheKeyFactory] for the isolated encrypted HLS transport segment cache.
 *
 * Strictly enforces DRM compliance boundaries:
 * - Never assigns a disk cache key to `.m3u8` / `.m3u` / `.mpd` playlists, key/license/cert URIs,
 *   or non-HTTP(S) / non-GET requests.
 * - Strips all ephemeral CDN query parameters and fragments while preserving normalized host+path
 *   and exact `#EXT-X-BYTERANGE` byte ranges.
 * - Partitions every key by `(serverId, accountScopeHash, identityPart)` so cross-account or
 *   cross-quality segments never collide and logout/uninstall cleanup removes all matching keys.
 *
 * Key format:
 * `encseg:<serverId>:<accountScopeHash>:<identityPart>:<normalizedHostPathWithoutQuery>:<rangeStart>-<rangeEnd>`
 */
@UnstableApi
class EncryptedHlsSegmentCacheKeyFactory(
    private val serverId: ServerId,
    private val accountScopeHash: String,
    private val songId: String,
    private val qualityTier: AudioQualityTier,
    private val cacheIdentityKey: String? = null,
) : CacheKeyFactory {

    override fun buildCacheKey(dataSpec: DataSpec): String {
        val explicitKey = dataSpec.key
        if (!explicitKey.isNullOrBlank() && explicitKey.startsWith("$KEY_PREFIX:")) {
            return explicitKey
        }
        return buildSegmentCacheKeyOrNull(dataSpec)
            ?: "$BYPASS_KEY_PREFIX${dataSpec.uri}"
    }

    /**
     * Builds a stable encrypted-segment disk cache key for [dataSpec], or returns `null` when
     * [dataSpec] targets a manifest/playlist, DRM key/license/cert endpoint, non-GET request, or
     * non-HTTP(S) URI that must strictly bypass disk caching.
     */
    fun buildSegmentCacheKeyOrNull(dataSpec: DataSpec): String? = buildSegmentCacheKeyOrNull(
        serverId = serverId,
        accountScopeHash = accountScopeHash,
        songId = songId,
        qualityTier = qualityTier,
        cacheIdentityKey = cacheIdentityKey,
        segmentUri = dataSpec.uri.toString(),
        position = dataSpec.position,
        length = dataSpec.length,
        httpMethod = dataSpec.httpMethod,
    )

    companion object {
        const val KEY_PREFIX: String = "encseg"
        const val DEFAULT_ACCOUNT_SCOPE_HASH: String = "anon"
        internal const val BYPASS_KEY_PREFIX: String = "encseg_bypass:"
        private const val MAX_TOKEN_LENGTH: Int = 160
        private const val MAX_HOST_PATH_LENGTH: Int = 384

        private val MANIFEST_EXTENSIONS = setOf(
            ".m3u8",
            ".m3u",
            ".mpd",
            ".key",
            ".cer",
            ".crt",
            ".der",
            ".pem",
            ".xml",
            ".json",
        )

        private val NON_SEGMENT_PATH_SEGMENTS = setOf(
            "playlist",
            "playlists",
            "manifest",
            "manifests",
            "license",
            "licenses",
            "widevine",
            "fairplay",
            "clearkey",
            "provision",
            "provisioning",
            "cert",
            "certs",
            "certificate",
            "certificates",
            "key",
            "keys",
            "ckc",
            "spc",
        )

        private val MANIFEST_CONTENT_TYPES = setOf(
            "application/vnd.apple.mpegurl",
            "application/x-mpegurl",
            "audio/mpegurl",
            "audio/x-mpegurl",
            "application/dash+xml",
            "text/plain",
            "text/xml",
            "application/xml",
            "application/json",
            "text/html",
        )

        /**
         * Derives a privacy-safe, deterministic 24-hex account scope hash matching the canonical
         * plugin snapshot account partitioning rule. Never retains raw user IDs or tokens.
         */
        fun computeAccountScopeHash(loggedIn: Boolean, accountId: String?): String {
            val normalizedAccount = if (loggedIn) {
                accountId?.trim()?.takeIf { it.isNotEmpty() } ?: "_authenticated"
            } else {
                "_guest"
            }
            val canonical = "v1|loggedIn=$loggedIn|account=$normalizedAccount"
            val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            return digest.take(12).joinToString("") { "%02x".format(it) }
        }

        fun computeAccountScopeHash(authState: PluginAuthState?): String {
            if (authState == null) return DEFAULT_ACCOUNT_SCOPE_HASH
            val identifier = authState.account?.id?.trim()?.takeIf { it.isNotEmpty() }
                ?: authState.account?.nickname?.trim()?.takeIf { it.isNotEmpty() }
            return computeAccountScopeHash(loggedIn = authState.loggedIn, accountId = identifier)
        }

        /**
         * Returns `true` when [rawUri] points to an HLS/DASH manifest playlist, DRM license/key/cert
         * endpoint, or non-HTTP(S) scheme that MUST bypass the encrypted segment disk cache.
         */
        fun isManifestOrNonSegmentUri(rawUri: String?): Boolean {
            val trimmed = rawUri?.trim()?.takeIf { it.isNotEmpty() } ?: return true
            val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return true
            val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return true
            if (scheme != "http" && scheme != "https") return true
            if (parsed.host.isNullOrBlank()) return true

            val rawPath = parsed.rawPath.orEmpty().lowercase(Locale.ROOT)
            if (MANIFEST_EXTENSIONS.any { rawPath.endsWith(it) }) return true

            val pathSegments = rawPath.split('/').filter { it.isNotEmpty() }
            for (seg in pathSegments) {
                val baseSeg = seg.substringBefore(';')
                if (baseSeg in NON_SEGMENT_PATH_SEGMENTS) return true
                if (MANIFEST_EXTENSIONS.any { baseSeg.endsWith(it) }) return true
            }

            val rawQuery = parsed.rawQuery?.lowercase(Locale.ROOT).orEmpty()
            if (rawQuery.isNotEmpty()) {
                val queryTokens = rawQuery.split('&')
                for (pair in queryTokens) {
                    val eqIdx = pair.indexOf('=')
                    if (eqIdx <= 0) continue
                    val k = pair.substring(0, eqIdx)
                    val v = pair.substring(eqIdx + 1)
                    if ((k == "format" || k == "type" || k == "ext" || k == "manifest") &&
                        (v == "m3u8" || v == "m3u" || v == "mpd" || v == "playlist" || v == "hls_playlist")
                    ) {
                        return true
                    }
                }
            }
            return false
        }

        /**
         * Returns `true` when an HTTP `Content-Type` header identifies a playlist/manifest or
         * text/XML/JSON payload that must never be written to the encrypted segment cache.
         */
        fun isManifestContentType(contentType: String?): Boolean {
            val normalized = contentType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotEmpty() }
                ?: return false
            return normalized in MANIFEST_CONTENT_TYPES ||
                normalized.endsWith("mpegurl") ||
                normalized.startsWith("text/")
        }

        /**
         * Content-sniffing defense-in-depth guard: returns `true` when [bytes] starts with an HLS
         * `#EXTM3U` header or XML/DASH MPD document (allowing optional UTF-8 BOM and whitespace).
         */
        fun looksLikeHlsPlaylistContent(
            bytes: ByteArray,
            offset: Int = 0,
            length: Int = bytes.size - offset,
        ): Boolean {
            if (offset < 0 || length <= 0 || offset + length > bytes.size) return false
            var idx = offset
            val end = offset + length
            if (end - idx >= 3 &&
                bytes[idx] == 0xEF.toByte() &&
                bytes[idx + 1] == 0xBB.toByte() &&
                bytes[idx + 2] == 0xBF.toByte()
            ) {
                idx += 3
            }
            while (idx < end && bytes[idx].toInt().let { it == ' '.code || it == '\t'.code || it == '\r'.code || it == '\n'.code }) {
                idx++
            }
            val remaining = end - idx
            if (remaining < 4) return false
            return startsWithAscii(bytes, idx, end, "#EXTM3U") ||
                startsWithAscii(bytes, idx, end, "#EXT-X-") ||
                startsWithAscii(bytes, idx, end, "<?xml") ||
                startsWithAscii(bytes, idx, end, "<MPD")
        }

        /**
         * Builds the canonical signature-stripped cache key for an encrypted HLS `#EXT-X-MAP` or
         * media segment, or returns `null` when the request must bypass disk caching.
         */
        fun buildSegmentCacheKeyOrNull(
            serverId: ServerId,
            accountScopeHash: String,
            songId: String,
            qualityTier: AudioQualityTier,
            cacheIdentityKey: String?,
            segmentUri: String,
            position: Long = 0L,
            length: Long = C.LENGTH_UNSET.toLong(),
            httpMethod: Int = DataSpec.HTTP_METHOD_GET,
        ): String? {
            if (httpMethod != DataSpec.HTTP_METHOD_GET) return null
            if (position < 0L) return null
            if (length != C.LENGTH_UNSET.toLong() && length <= 0L) return null
            if (isManifestOrNonSegmentUri(segmentUri)) return null

            val normalizedHostPath = normalizeHostPathWithoutQuery(segmentUri) ?: return null
            val safeScope = sanitizeToken(accountScopeHash) ?: DEFAULT_ACCOUNT_SCOPE_HASH
            val identityPart = ResolvedStreamMedia.sanitizeCacheIdentityKey(cacheIdentityKey)
                ?: run {
                    val safeSongId = sanitizeToken(songId) ?: return null
                    "$safeSongId:${qualityTier.wireKey}"
                }

            val rangeEnd = if (length == C.LENGTH_UNSET.toLong()) {
                RANGE_EOF
            } else {
                val endInclusive = position + length - 1L
                if (endInclusive < position) return null // overflow guard
                endInclusive.toString()
            }
            return "$KEY_PREFIX:${serverId.value}:$safeScope:$identityPart:$normalizedHostPath:$position-$rangeEnd"
        }

        fun keyPrefixForServer(serverId: ServerId): String = "$KEY_PREFIX:${serverId.value}:"

        fun keyPrefixForScope(serverId: ServerId, accountScopeHash: String): String {
            val safeScope = sanitizeToken(accountScopeHash) ?: DEFAULT_ACCOUNT_SCOPE_HASH
            return "$KEY_PREFIX:${serverId.value}:$safeScope:"
        }

        /**
         * Extracts the owning [ServerId] from an `encseg:<serverId>:...` key, properly preserving
         * colon-prefixed `plugin:<id>` and `local:<id>` IDs.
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

        internal fun normalizeHostPathWithoutQuery(rawUri: String): String? {
            val parsed = runCatching { URI(rawUri.trim()) }.getOrNull() ?: return null
            val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = parsed.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            val port = parsed.port
            val portSuffix = when {
                port <= 0 -> ""
                scheme == "http" && port == 80 -> ""
                scheme == "https" && port == 443 -> ""
                else -> ":$port"
            }
            val rawPath = parsed.rawPath.orEmpty()
            val collapsedPath = buildString(rawPath.length) {
                var prevSlash = false
                for (ch in rawPath) {
                    if (ch == '/') {
                        if (!prevSlash) append(ch)
                        prevSlash = true
                    } else if (!ch.isWhitespace() && ch.code >= 0x20) {
                        append(ch)
                        prevSlash = false
                    }
                }
            }.ifEmpty { "/" }
            val combined = "$host$portSuffix$collapsedPath"
            return if (combined.length <= MAX_HOST_PATH_LENGTH) {
                combined
            } else {
                val digest = MessageDigest.getInstance("SHA-256")
                    .digest(combined.toByteArray(Charsets.UTF_8))
                    .take(16)
                    .joinToString("") { "%02x".format(it) }
                "$host$portSuffix/h_$digest"
            }
        }

        private fun sanitizeToken(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val filtered = buildString(minOf(trimmed.length, MAX_TOKEN_LENGTH)) {
                for (ch in trimmed) {
                    if (length >= MAX_TOKEN_LENGTH) break
                    if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '@') {
                        append(ch)
                    }
                }
            }
            return filtered.takeIf { it.isNotEmpty() && !it.all { ch -> ch == '.' } }
        }

        private fun startsWithAscii(bytes: ByteArray, offset: Int, end: Int, prefix: String): Boolean {
            if (end - offset < prefix.length) return false
            for (i in prefix.indices) {
                if (bytes[offset + i].toInt().toChar() != prefix[i]) return false
            }
            return true
        }

        private const val RANGE_EOF: String = "eof"
    }
}
