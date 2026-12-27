package com.amplayer.navidrome.core.playback.cache

import java.net.URI
import java.util.Base64
import java.util.Locale

/**
 * Pure-Kotlin HLS playlist parser & prefetch planner (RFC 8216 subset).
 *
 * Detects master vs media `.m3u8` playlists, selects the preferred audio variant URI, extracts
 * `#EXT-X-MAP` (including optional `BYTERANGE`), initial `#EXTINF` segments (including
 * `#EXT-X-BYTERANGE`), and optional inline Widevine `#EXT-X-KEY` PSSH init data.
 */
internal object HlsPrefetchPlanner {

    data class ByteRangeSpec(
        val length: Long,
        val offset: Long,
    ) {
        init {
            require(length > 0L) { "ByteRangeSpec length must be > 0" }
            require(offset >= 0L) { "ByteRangeSpec offset must be >= 0" }
        }

        val endInclusive: Long
            get() = offset + length - 1L
    }

    data class HlsFetchTarget(
        val uri: String,
        val byteRange: ByteRangeSpec? = null,
        val durationSeconds: Double = 0.0,
        val isInitMap: Boolean = false,
    )

    data class HlsMediaPrefetchPlan(
        val initMap: HlsFetchTarget?,
        val segments: List<HlsFetchTarget>,
        val widevinePsshBytes: ByteArray? = null,
    )

    private data class AudioRendition(
        val groupId: String?,
        val uri: String,
        val isDefault: Boolean,
        val isAutoSelect: Boolean,
    )

    private data class StreamVariant(
        val uri: String,
        val bandwidth: Long,
        val audioGroupId: String?,
    )

    fun isMasterPlaylist(playlistText: String): Boolean {
        var sawStreamInf = false
        var sawMedia = false
        var sawExtInf = false
        for (rawLine in playlistText.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("#EXT-X-STREAM-INF:")) sawStreamInf = true
            else if (line.startsWith("#EXT-X-MEDIA:")) sawMedia = true
            else if (line.startsWith("#EXTINF:")) sawExtInf = true
        }
        return !sawExtInf && (sawStreamInf || sawMedia)
    }

    /**
     * Selects the best audio media-playlist URI from an HLS master playlist, preferring a matching
     * or default `#EXT-X-MEDIA:TYPE=AUDIO` URI if present, else the highest-bandwidth
     * `#EXT-X-STREAM-INF` URI.
     */
    fun selectBestAudioVariantUri(masterUrl: String, playlistText: String): String? {
        val audioRenditions = mutableListOf<AudioRendition>()
        val variants = mutableListOf<StreamVariant>()

        val lines = playlistText.lineSequence().map { it.trim() }.toList()
        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            if (line.startsWith("#EXT-X-MEDIA:")) {
                val attrs = parseAttributes(line.substringAfter("#EXT-X-MEDIA:"))
                if (attrs["TYPE"].equals("AUDIO", ignoreCase = true)) {
                    val rawUri = attrs["URI"]?.takeIf { it.isNotBlank() }
                    if (rawUri != null) {
                        audioRenditions += AudioRendition(
                            groupId = attrs["GROUP-ID"]?.takeIf { it.isNotBlank() },
                            uri = rawUri,
                            isDefault = attrs["DEFAULT"].equals("YES", ignoreCase = true),
                            isAutoSelect = attrs["AUTOSELECT"].equals("YES", ignoreCase = true),
                        )
                    }
                }
            } else if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val attrs = parseAttributes(line.substringAfter("#EXT-X-STREAM-INF:"))
                val bandwidth = attrs["BANDWIDTH"]?.toLongOrNull()
                    ?: attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                    ?: 0L
                val audioGroupId = attrs["AUDIO"]?.takeIf { it.isNotBlank() }
                var nextIdx = index + 1
                while (nextIdx < lines.size && (lines[nextIdx].isEmpty() || lines[nextIdx].startsWith("#"))) {
                    nextIdx++
                }
                if (nextIdx < lines.size) {
                    variants += StreamVariant(
                        uri = lines[nextIdx],
                        bandwidth = bandwidth,
                        audioGroupId = audioGroupId,
                    )
                    index = nextIdx
                }
            }
            index++
        }

        val bestVariant = variants.maxByOrNull { it.bandwidth }

        if (bestVariant?.audioGroupId != null) {
            val matching = audioRenditions.filter { it.groupId == bestVariant.audioGroupId }
            val chosenRendition = matching.firstOrNull { it.isDefault }
                ?: matching.firstOrNull { it.isAutoSelect }
                ?: matching.firstOrNull()
            if (chosenRendition != null) {
                return resolveRelativeUri(masterUrl, chosenRendition.uri)
            }
        }

        if (audioRenditions.isNotEmpty()) {
            val defaultRendition = audioRenditions.firstOrNull { it.isDefault }
                ?: if (bestVariant == null) {
                    audioRenditions.firstOrNull { it.isAutoSelect } ?: audioRenditions.firstOrNull()
                } else {
                    null
                }
            if (defaultRendition != null) {
                return resolveRelativeUri(masterUrl, defaultRendition.uri)
            }
        }

        if (bestVariant != null) {
            return resolveRelativeUri(masterUrl, bestVariant.uri)
        }

        return null
    }

    /**
     * Extracts `#EXT-X-MAP` (with optional `BYTERANGE`), inline Widevine `#EXT-X-KEY` PSSH data,
     * and the initial `#EXTINF` segments (with optional `#EXT-X-BYTERANGE`) whose cumulative
     * duration reaches [targetDurationSeconds] capped at [maxSegments] segments.
     */
    fun planMediaPlaylist(
        mediaPlaylistUrl: String,
        playlistText: String,
        targetDurationSeconds: Double = DEFAULT_TARGET_DURATION_SECONDS,
        maxSegments: Int = DEFAULT_MAX_SEGMENTS,
    ): HlsMediaPrefetchPlan {
        val safeMaxSegments = maxSegments.coerceAtLeast(1)
        val safeTargetDuration = targetDurationSeconds.coerceAtLeast(1.0)

        var initMap: HlsFetchTarget? = null
        var widevinePssh: ByteArray? = null
        val segments = mutableListOf<HlsFetchTarget>()
        var pendingDuration: Double? = null
        var pendingByteRange: ByteRangeSpec? = null
        var lastSegmentRangeEnd: Long = 0L
        var cumulativeDuration = 0.0

        for (rawLine in playlistText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-KEY:") -> {
                    if (widevinePssh == null) {
                        widevinePssh = parseWidevinePsshFromKeyTag(line.substringAfter("#EXT-X-KEY:"))
                    }
                }

                line.startsWith("#EXT-X-MAP:") -> {
                    if (initMap == null && segments.isEmpty()) {
                        val attrs = parseAttributes(line.substringAfter("#EXT-X-MAP:"))
                        val rawUri = attrs["URI"]?.takeIf { it.isNotBlank() }
                        val resolvedUri = rawUri?.let { resolveRelativeUri(mediaPlaylistUrl, it) }
                        if (resolvedUri != null) {
                            val byteRange = attrs["BYTERANGE"]?.let { parseByteRange(it, defaultOffset = 0L) }
                            initMap = HlsFetchTarget(
                                uri = resolvedUri,
                                byteRange = byteRange,
                                durationSeconds = 0.0,
                                isInitMap = true,
                            )
                        }
                    }
                }

                line.startsWith("#EXTINF:") -> {
                    val rawDuration = line.substringAfter("#EXTINF:").substringBefore(',').trim()
                    pendingDuration = rawDuration.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
                }

                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val spec = parseByteRange(
                        raw = line.substringAfter("#EXT-X-BYTERANGE:").trim(),
                        defaultOffset = lastSegmentRangeEnd,
                    )
                    if (spec != null) {
                        pendingByteRange = spec
                        lastSegmentRangeEnd = spec.offset + spec.length
                    }
                }

                line.startsWith("#") -> {
                    // Other HLS tags ignored for prefetch planning.
                }

                else -> {
                    val resolvedUri = resolveRelativeUri(mediaPlaylistUrl, line)
                    val segDuration = pendingDuration ?: 0.0
                    val segRange = pendingByteRange
                    pendingDuration = null
                    pendingByteRange = null

                    if (resolvedUri != null) {
                        segments += HlsFetchTarget(
                            uri = resolvedUri,
                            byteRange = segRange,
                            durationSeconds = segDuration,
                            isInitMap = false,
                        )
                        cumulativeDuration += segDuration
                        if (segments.size >= safeMaxSegments || cumulativeDuration >= safeTargetDuration) {
                            break
                        }
                    }
                }
            }
        }

        return HlsMediaPrefetchPlan(
            initMap = initMap,
            segments = segments,
            widevinePsshBytes = widevinePssh,
        )
    }

    internal fun parseWidevinePsshFromKeyTag(rawAttrs: String): ByteArray? {
        val attrs = parseAttributes(rawAttrs)
        val keyFormat = attrs["KEYFORMAT"]?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (keyFormat != WIDEVINE_KEYFORMAT_URN) return null
        val uri = attrs["URI"]?.trim() ?: return null
        val base64MarkerIdx = uri.indexOf(";base64,", ignoreCase = true)
        if (base64MarkerIdx < 0) return null
        val payload = uri.substring(base64MarkerIdx + ";base64,".length).trim()
        if (payload.isEmpty()) return null
        return runCatching { Base64.getDecoder().decode(payload) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    internal fun parseByteRange(raw: String, defaultOffset: Long): ByteRangeSpec? {
        val cleaned = raw.trim().trim('"')
        if (cleaned.isEmpty()) return null
        val atIdx = cleaned.indexOf('@')
        return if (atIdx >= 0) {
            val length = cleaned.substring(0, atIdx).toLongOrNull() ?: return null
            val offset = cleaned.substring(atIdx + 1).toLongOrNull() ?: return null
            if (length <= 0L || offset < 0L) null else ByteRangeSpec(length = length, offset = offset)
        } else {
            val length = cleaned.toLongOrNull() ?: return null
            if (length <= 0L || defaultOffset < 0L) null else ByteRangeSpec(length = length, offset = defaultOffset)
        }
    }

    internal fun parseAttributes(raw: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var i = 0
        val n = raw.length
        while (i < n) {
            while (i < n && (raw[i] == ',' || raw[i].isWhitespace())) i++
            if (i >= n) break
            val eqIdx = raw.indexOf('=', i)
            if (eqIdx < 0) break
            val key = raw.substring(i, eqIdx).trim().uppercase(Locale.ROOT)
            var vStart = eqIdx + 1
            while (vStart < n && raw[vStart].isWhitespace()) vStart++
            if (vStart >= n) {
                if (key.isNotEmpty()) result[key] = ""
                break
            }
            val value: String
            if (raw[vStart] == '"') {
                val closeQuote = raw.indexOf('"', vStart + 1)
                if (closeQuote < 0) {
                    value = raw.substring(vStart + 1)
                    i = n
                } else {
                    value = raw.substring(vStart + 1, closeQuote)
                    i = closeQuote + 1
                }
            } else {
                val nextComma = raw.indexOf(',', vStart)
                if (nextComma < 0) {
                    value = raw.substring(vStart).trim()
                    i = n
                } else {
                    value = raw.substring(vStart, nextComma).trim()
                    i = nextComma + 1
                }
            }
            if (key.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }

    internal fun resolveRelativeUri(baseUrl: String, relativeOrAbsolute: String): String? {
        val candidate = relativeOrAbsolute.trim().trim('"')
        if (candidate.isEmpty()) return null
        return runCatching {
            val resolved = URI(baseUrl.trim()).resolve(candidate)
            val scheme = resolved.scheme?.lowercase(Locale.ROOT)
            if (scheme == "http" || scheme == "https") resolved.toString() else null
        }.getOrNull()
    }

    const val DEFAULT_TARGET_DURATION_SECONDS: Double = 12.0
    const val DEFAULT_MAX_SEGMENTS: Int = 3
    private const val WIDEVINE_KEYFORMAT_URN: String = "urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"
}
