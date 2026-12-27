package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * Logical audio quality tiers used across plugin stream resolution, `amplayer://stream` URIs,
 * and `SimpleCache` key partitioning so switching quality never collides with cached bytes.
 */
enum class AudioQualityTier(
    val wireKey: String,
    val musicFreeKey: String,
    val lxMusicKey: String,
    val displayName: String,
    val displaySubtitle: String,
) {
    LOW("low", "low", "128k", "Low", "Low · Data Saver"),
    STANDARD("standard", "standard", "128k", "Standard", "Standard · 128k"),
    HIGH("high", "high", "320k", "Very High", "Very High · 320k"),
    LOSSLESS("lossless", "super", "flac", "Lossless", "Lossless · FLAC"),
    HI_RES("hires", "super", "flac24bit", "Hi-Res", "Hi-Res Lossless · Hi-Res"),
    ;

    companion object {
        /** Ceiling selector display order from highest quality down to lowest. */
        val CEILING_ORDER: List<AudioQualityTier> = listOf(HI_RES, LOSSLESS, HIGH, STANDARD, LOW)

        fun fromWireKey(raw: String?): AudioQualityTier? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "low" -> LOW
                "standard", "128k" -> STANDARD
                "high", "320k" -> HIGH
                "lossless", "super", "flac" -> LOSSLESS
                "hires", "hi_res", "hi-res", "flac24bit" -> HI_RES
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }

        fun fromMusicFreeKey(raw: String?): AudioQualityTier =
            fromWireKey(raw) ?: STANDARD
    }
}

/**
 * Caching directive used for both ephemeral stream URL reuse (`cachePolicy` / plugin `cacheControl`)
 * and local audio byte caching in Media3's bounded `SimpleCache` (`audioByteCachePolicy`).
 */
enum class StreamCachePolicy {
    /** Caching is permitted within host-enforced bounds. */
    ALLOW,

    /** Must not be stored or reused beyond immediate consumption. */
    NO_STORE,
    ;

    companion object {
        fun fromWireKey(raw: String?): StreamCachePolicy? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "allow", "cache", "store", "default", "true" -> ALLOW
                "no-store", "no_store", "nostore", "no-cache", "no_cache", "none", "false" -> NO_STORE
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }
    }
}

/**
 * Transport / container packaging format of a resolved audio stream.
 */
enum class StreamMediaFormat(val wireKey: String) {
    PROGRESSIVE("progressive"),
    HLS("hls"),
    DASH("dash"),
    SABR("sabr"),
    ;

    companion object {
        private val HLS_MIMES = setOf(
            "application/x-mpegurl",
            "application/vnd.apple.mpegurl",
            "audio/mpegurl",
            "audio/x-mpegurl",
        )
        private const val DASH_MIME = "application/dash+xml"

        fun fromWireKey(raw: String?): StreamMediaFormat? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "progressive", "direct", "http" -> PROGRESSIVE
                "hls", "m3u8" -> HLS
                "dash", "mpd" -> DASH
                "sabr" -> SABR
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }

        /**
         * Resolves the effective [StreamMediaFormat]: explicit [HLS], [DASH], or [SABR]
         * declarations win and are never downgraded; otherwise infers HLS from `.m3u8` /
         * `application/x-mpegURL` / `application/vnd.apple.mpegurl` and DASH from `.mpd` /
         * `application/dash+xml`, defaulting to [PROGRESSIVE].
         */
        fun infer(
            explicit: StreamMediaFormat?,
            mimeType: String?,
            uri: String?,
        ): StreamMediaFormat {
            if (explicit == HLS || explicit == DASH || explicit == SABR) return explicit
            val normalizedMime = mimeType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotEmpty() }
            if (normalizedMime != null) {
                if (normalizedMime in HLS_MIMES) return HLS
                if (normalizedMime == DASH_MIME) return DASH
            }
            val pathPart = uri
                ?.trim()
                ?.substringBefore('#')
                ?.substringBefore('?')
                ?.lowercase(Locale.ROOT)
                .orEmpty()
            if (pathPart.endsWith(".m3u8")) return HLS
            if (pathPart.endsWith(".mpd")) return DASH
            return explicit ?: PROGRESSIVE
        }
    }
}

/**
 * Standard Android MediaDrm schemes supported by the clean-room Media3 host pipeline.
 */
enum class PluginDrmScheme(val wireKey: String) {
    WIDEVINE("widevine"),
    CLEARKEY("clearkey"),
    ;

    companion object {
        fun fromWireKey(raw: String?): PluginDrmScheme? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "widevine", "edef8ba9-79d6-4ace-a3c8-27dcd51d21ed" -> WIDEVINE
                "clearkey", "clear_key", "clear-key", "e2719d58-a985-b3c9-781a-b030af78d30e" -> CLEARKEY
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }
    }
}

/**
 * Declarative per-stream MediaDrm configuration returned by a plugin's `getMediaSource`.
 * Sensitive license headers, server certificates, and context payloads must never be logged.
 */
data class PluginDrmConfig(
    val scheme: PluginDrmScheme,
    val licenseUrl: String? = null,
    val licenseHeaders: Map<String, String> = emptyMap(),
    val serverCertificateBase64: String? = null,
    val multiSession: Boolean = false,
    val usePluginLicenseHook: Boolean = false,
    val keyRequestContextJson: String? = null,
) {
    override fun toString(): String =
        "PluginDrmConfig(scheme=$scheme, hasLicenseUrl=${!licenseUrl.isNullOrBlank()}, " +
            "licenseHeaderKeys=${licenseHeaders.keys.sorted()}, " +
            "hasServerCertificate=${!serverCertificateBase64.isNullOrBlank()}, " +
            "multiSession=$multiSession, usePluginLicenseHook=$usePluginLicenseHook, " +
            "hasContext=${!keyRequestContextJson.isNullOrBlank()})"
}

/**
 * Client identification forwarded in SABR `StreamerContext.client_info`.
 */
data class PluginSabrClientInfo(
    val clientName: Int,
    val clientVersion: String,
    val hl: String? = null,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
) {
    init {
        require(clientName > 0) { "PluginSabrClientInfo clientName must be positive" }
        require(clientVersion.isNotBlank()) { "PluginSabrClientInfo clientVersion must not be blank" }
    }
}

/**
 * Single candidate audio track descriptor inside [PluginSabrConfig].
 *
 * Unsigned 64-bit [lastModified] is carried across the JS boundary as a canonical decimal string
 * (`"0"`..`18446744073709551615`), cleanly distinguishing absent (`null`) from explicit zero (`"0"`).
 */
data class PluginSabrAudioFormat(
    val itag: Int,
    val lastModified: String? = null,
    val xtags: String = "",
    val mimeType: String,
    val codecs: String,
    val bitrateBps: Int,
    val averageBitrateBps: Int? = null,
    val sampleRateHz: Int? = null,
    val channels: Int? = null,
    val approxDurationMs: Long? = null,
    val audioQuality: String? = null,
    val language: String? = null,
    val audioTrackId: String? = null,
    val audioTrackDisplayName: String? = null,
    val isOriginal: Boolean? = null,
    val isDefault: Boolean? = null,
    val isDrc: Boolean = false,
    val isVb: Boolean = false,
    val loudnessDb: Double? = null,
    val contentLengthBytes: Long? = null,
    val initRangeStart: Long? = null,
    val initRangeEnd: Long? = null,
    val indexRangeStart: Long? = null,
    val indexRangeEnd: Long? = null,
) {
    init {
        require(itag > 0) { "PluginSabrAudioFormat itag must be positive" }
        if (lastModified != null) {
            require(isValidUint64Decimal(lastModified)) {
                "PluginSabrAudioFormat lastModified must be a valid unsigned 64-bit decimal string"
            }
        }
        require(mimeType.isNotBlank()) { "PluginSabrAudioFormat mimeType must not be blank" }
        require(codecs.isNotBlank()) { "PluginSabrAudioFormat codecs must not be blank" }
        require(bitrateBps > 0) { "PluginSabrAudioFormat bitrateBps must be positive" }
    }

    /**
     * Parses [lastModified] into an unsigned 64-bit value (two's-complement bit pattern in Kotlin
     * [Long], ready for Protobuf `uint64` varint encoding), or `null` when absent.
     */
    fun lastModifiedUint64OrNull(): Long? = lastModified?.let(java.lang.Long::parseUnsignedLong)

    companion object {
        fun isValidUint64Decimal(raw: String): Boolean {
            if (raw.isEmpty() || raw.length > 20 || !raw.all { it in '0'..'9' }) return false
            return runCatching { java.lang.Long.parseUnsignedLong(raw) }.isSuccess
        }
    }
}

/**
 * Bounded short-lived, memory-only initial SABR context entry provided at session launch.
 * Values are opaque Base64 payloads and must never be persisted or logged.
 */
data class PluginSabrContextEntry(
    val type: Int,
    val valueBase64: String,
    val sendByDefault: Boolean = true,
) {
    init {
        require(type > 0) { "PluginSabrContextEntry type must be positive" }
        require(valueBase64.isNotBlank()) { "PluginSabrContextEntry valueBase64 must not be blank" }
    }

    override fun toString(): String =
        "PluginSabrContextEntry(type=$type, value=[REDACTED len=${valueBase64.length}], sendByDefault=$sendByDefault)"
}

/**
 * Immutable SABR v1 VoD audio launch configuration returned by a plugin's `getMediaSource`.
 *
 * Runtime request state (buffered ranges, active playback cookie, sequence counter, redirects, and
 * context updates) belongs exclusively to the active playback instance in `:core:playback`.
 * Instances must never be persisted to Room, queue snapshots, disk caches, or diagnostic logs.
 */
data class PluginSabrConfig(
    val version: Int = SUPPORTED_VERSION,
    val videoId: String,
    val durationMs: Long? = null,
    val videoPlaybackUstreamerConfigBase64: String,
    val clientInfo: PluginSabrClientInfo,
    val audioFormats: List<PluginSabrAudioFormat>,
    val poTokenBase64: String? = null,
    val initialSabrContexts: List<PluginSabrContextEntry> = emptyList(),
    val initialPlaybackCookieBase64: String? = null,
) {
    init {
        require(version == SUPPORTED_VERSION) { "Unsupported PluginSabrConfig version: $version" }
        require(videoId.isNotBlank() && videoId.length <= MAX_VIDEO_ID_LENGTH) {
            "PluginSabrConfig videoId must be 1..$MAX_VIDEO_ID_LENGTH characters"
        }
        if (durationMs != null) {
            require(durationMs > 0L) { "PluginSabrConfig durationMs must be positive" }
        }
        require(videoPlaybackUstreamerConfigBase64.isNotBlank()) {
            "PluginSabrConfig videoPlaybackUstreamerConfigBase64 must not be blank"
        }
        require(audioFormats.isNotEmpty() && audioFormats.size <= MAX_AUDIO_FORMATS) {
            "PluginSabrConfig audioFormats must contain 1..$MAX_AUDIO_FORMATS items"
        }
        require(initialSabrContexts.size <= MAX_INITIAL_SABR_CONTEXTS) {
            "PluginSabrConfig initialSabrContexts must contain at most $MAX_INITIAL_SABR_CONTEXTS items"
        }
    }

    override fun toString(): String =
        "PluginSabrConfig(version=$version, videoId=[REDACTED len=${videoId.length}], " +
            "durationMs=$durationMs, ustreamerConfig=[REDACTED len=${videoPlaybackUstreamerConfigBase64.length}], " +
            "clientInfo=$clientInfo, audioFormats=${audioFormats.size}, " +
            "hasPoToken=${!poTokenBase64.isNullOrBlank()}, " +
            "initialSabrContexts=${initialSabrContexts.size}, " +
            "hasInitialPlaybackCookie=${!initialPlaybackCookieBase64.isNullOrBlank()})"

    companion object {
        const val SUPPORTED_VERSION: Int = 1
        const val MAX_USTREAMER_CONFIG_DECODED_BYTES: Int = 32 * 1024
        const val MAX_PO_TOKEN_DECODED_BYTES: Int = 8 * 1024
        const val MAX_PLAYBACK_COOKIE_DECODED_BYTES: Int = 8 * 1024
        const val MAX_INITIAL_SABR_CONTEXTS: Int = 8
        const val MAX_SABR_CONTEXT_DECODED_BYTES: Int = 8 * 1024
        const val MAX_AUDIO_FORMATS: Int = 64
        const val MAX_VIDEO_ID_LENGTH: Int = 128
        const val MIN_TTL_SECONDS: Long = 10L
        const val MAX_TTL_SECONDS: Long = 6L * 3_600L
    }
}

/**
 * Host-to-plugin SABR capability advertisement and session-reload parameters passed inside
 * [StreamResolutionHints.sabr].
 *
 * [sessionCorrelationId] is a host-internal per-playback-instance identifier used to prevent
 * cross-session single-flight coalescing and correlate redacted diagnostic logs; it is never
 * forwarded to plugin JavaScript.
 */
data class SabrResolutionHints(
    val version: Int = SUPPORTED_VERSION,
    val audioContainers: List<String> = DEFAULT_AUDIO_CONTAINERS,
    val positionMs: Long? = null,
    val reloadContextBase64: String? = null,
    val reloadToken: String? = null,
    val sessionCorrelationId: String? = null,
) {
    init {
        require(version == SUPPORTED_VERSION) { "Unsupported SabrResolutionHints version: $version" }
        if (positionMs != null) {
            require(positionMs >= 0L) { "SabrResolutionHints positionMs must be >= 0" }
        }
    }

    /** Canonicalized lowercase container MIME list (`audio/mp4`, `audio/webm`, ...). */
    fun normalizedAudioContainers(): List<String> = audioContainers
        .asSequence()
        .mapNotNull(::normalizeContainerMime)
        .distinct()
        .sorted()
        .toList()

    /** True when this resolution request refreshes/reloads an active SABR playback session. */
    val isReloadRequest: Boolean
        get() = positionMs != null || !reloadContextBase64.isNullOrBlank() || !reloadToken.isNullOrBlank()

    override fun toString(): String =
        "SabrResolutionHints(version=$version, audioContainers=${normalizedAudioContainers()}, " +
            "positionMs=$positionMs, hasReloadContext=${!reloadContextBase64.isNullOrBlank()}, " +
            "hasReloadToken=${!reloadToken.isNullOrBlank()}, correlationId=${sessionCorrelationId ?: "none"})"

    companion object {
        const val SUPPORTED_VERSION: Int = 1
        const val CONTAINER_AUDIO_MP4: String = "audio/mp4"
        const val CONTAINER_AUDIO_WEBM: String = "audio/webm"
        val DEFAULT_AUDIO_CONTAINERS: List<String> = listOf(CONTAINER_AUDIO_MP4, CONTAINER_AUDIO_WEBM)

        /**
         * Normalizes container MIME strings and common shorthand aliases (`mp4`/`m4a` -> `audio/mp4`,
         * `webm` -> `audio/webm`) into canonical lowercase MIME types.
         */
        fun normalizeContainerMime(raw: String?): String? {
            val cleaned = raw?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "mp4", "m4a", "fmp4", "audio/mp4", "audio/m4a", "audio/x-m4a" -> CONTAINER_AUDIO_MP4
                "webm", "audio/webm" -> CONTAINER_AUDIO_WEBM
                else -> if (cleaned.startsWith("audio/")) cleaned else null
            }
        }
    }
}

/**
 * Pure-JVM DRM license challenge passed from Media3's `MediaDrmCallback.executeKeyRequest` into
 * a plugin's optional `acquireDrmLicense(request)` sandbox hook.
 */
data class PluginDrmLicenseRequest(
    val scheme: PluginDrmScheme,
    val keyRequestBase64: String,
    val defaultUrl: String? = null,
    val requestType: String = "initial",
    val contextJson: String? = null,
    val licenseUrl: String? = null,
    val keyServerUrl: String? = null,
    val initDataBase64: String? = null,
    val keyIds: List<String> = emptyList(),
)

/**
 * Resolves MediaDrm license responses through an installed plugin's sandboxed `acquireDrmLicense`
 * hook when [PluginDrmConfig.usePluginLicenseHook] is enabled.
 */
interface PluginDrmLicenseResolver {
    fun supports(serverId: ServerId): Boolean = serverId.isPluginId

    suspend fun acquireDrmLicense(
        serverId: ServerId,
        request: PluginDrmLicenseRequest,
    ): Result<ByteArray>
}

/**
 * Ephemeral resolved media stream descriptor returned by [StreamUrlResolver].
 * Raw stream URIs must never be persisted to Room or playback queue snapshots.
 *
 * Caching and pre-warming axes:
 * - [cachePolicy]: ephemeral stream URL reuse (forced `NO_STORE` for preview/DRM/SABR).
 * - [audioByteCachePolicy]: plaintext `SimpleCache` for non-DRM progressive streams, or encrypted
 *   HLS transport segment cache (`allowEncryptedSegmentCache`) for DRM HLS streams.
 * - [allowPreload]: progressive `CacheWriter` preload (`effectiveAllowPreload`) or adaptive/DRM
 *   pre-warming (`effectiveAllowAdaptivePrewarm`); opt-out with `false`.
 */
data class ResolvedStreamMedia(
    val uri: String,
    val headers: Map<String, String> = emptyMap(),
    val expiresAtMs: Long? = null,
    val actualQuality: AudioQualityTier = AudioQualityTier.STANDARD,
    val isPreview: Boolean = false,
    val cachePolicy: StreamCachePolicy = StreamCachePolicy.NO_STORE,
    val mimeType: String? = null,
    val bitrateBps: Int? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val audioByteCachePolicy: StreamCachePolicy = StreamCachePolicy.ALLOW,
    val streamFormat: StreamMediaFormat = StreamMediaFormat.PROGRESSIVE,
    val drm: PluginDrmConfig? = null,
    val allowDownload: Boolean = drm == null && !isPreview && streamFormat != StreamMediaFormat.SABR,
    val allowPreload: Boolean = !isPreview && streamFormat != StreamMediaFormat.SABR,
    val preferChunkedRange: Boolean? = null,
    val chunkSizeBytes: Long? = null,
    val sabr: PluginSabrConfig? = null,
    val endpointId: String? = null,
    val supportsTranscodeOffsetSeek: Boolean = false,
    val fallbackCandidates: List<ResolvedStreamCandidate> = emptyList(),
    val isServerTranscoded: Boolean? = null,
    val sourceFormat: String? = null,
    val cacheIdentityKey: String? = null,
) {
    init {
        require(uri.isNotBlank()) { "ResolvedStreamMedia uri must not be blank" }
        if (streamFormat == StreamMediaFormat.SABR) {
            require(sabr != null) { "ResolvedStreamMedia with streamFormat=SABR requires non-null sabr config" }
            require(drm == null) { "ResolvedStreamMedia with streamFormat=SABR does not support DRM" }
        }
        if (sabr != null) require(streamFormat == StreamMediaFormat.SABR) {
            "ResolvedStreamMedia with non-null sabr config must declare streamFormat=SABR"
        }
    }

    /** Effective stream container/manifest format after MIME and URI extension inference. */
    val effectiveStreamFormat: StreamMediaFormat get() = StreamMediaFormat.infer(streamFormat, mimeType, uri)
    /** True when this resolved stream uses the stateful SABR audio transport. */
    val isSabr: Boolean get() = effectiveStreamFormat == StreamMediaFormat.SABR || sabr != null
    /** Whether the ephemeral stream URL itself may be reused beyond immediate open. */
    val allowUrlCache: Boolean get() = cachePolicy == StreamCachePolicy.ALLOW && !isPreview && drm == null && !isSabr

    /** Plaintext Media3 `SimpleCache` gate (always `false` for preview, DRM, and SABR). */
    val allowAudioByteCache: Boolean
        get() = audioByteCachePolicy == StreamCachePolicy.ALLOW && !isPreview && drm == null && !isSabr

    /** Alias for [allowAudioByteCache] used by plaintext `SimpleCache` routing and preload checks. */
    val allowDiskCache: Boolean get() = allowAudioByteCache

    /**
     * Encrypted-ciphertext-only HLS transport segment cache gate. Plaintext audio (`allowAudioByteCache`)
     * remains strictly `false` for DRM, `.m3u8` playlists are never persisted, and live MediaDrm
     * license validation is always required.
     */
    val allowEncryptedSegmentCache: Boolean
        get() = drm != null && !isPreview && !isSabr &&
            effectiveStreamFormat == StreamMediaFormat.HLS &&
            audioByteCachePolicy == StreamCachePolicy.ALLOW

    /** Whether progressive offline downloads are permitted (permanently `false` for DRM/preview/SABR/adaptive). */
    val effectiveAllowDownload: Boolean
        get() = allowDownload && !isPreview && drm == null && !isSabr && effectiveStreamFormat == StreamMediaFormat.PROGRESSIVE

    /** Whether progressive `CacheWriter` next-track preloading is permitted. */
    val effectiveAllowPreload: Boolean
        get() = allowPreload && allowAudioByteCache && !isSabr && effectiveStreamFormat == StreamMediaFormat.PROGRESSIVE

    /** Whether adaptive/DRM next-track pre-warming is permitted (default `true` unless preview, SABR, or opt-out). */
    val effectiveAllowAdaptivePrewarm: Boolean get() = !isPreview && !isSabr && allowPreload

    /** Sanitized optional cache identity key for segment/stream cache partitioning. */
    val effectiveCacheIdentityKey: String?
        get() = sanitizeCacheIdentityKey(cacheIdentityKey)

    /** Whether bounded chunked HTTP Range requests should be used (always `false` for non-progressive / SABR). */
    val effectivePreferChunkedRange: Boolean
        get() = if (isSabr || effectiveStreamFormat != StreamMediaFormat.PROGRESSIVE) {
            false
        } else {
            preferChunkedRange ?: true
        }

    /** Effective bounded Range chunk size (clamped to `[256 KiB, 4 MiB]`, default `1 MiB`). */
    val effectiveChunkSizeBytes: Long
        get() = (chunkSizeBytes ?: DEFAULT_CHUNKED_RANGE_BYTES)
            .coerceIn(MIN_CHUNKED_RANGE_BYTES, MAX_CHUNKED_RANGE_BYTES)

    fun isExpiredAt(
        nowEpochMs: Long,
        safetyWindowMs: Long = DEFAULT_EXPIRY_SAFETY_WINDOW_MS,
    ): Boolean {
        val expiry = expiresAtMs ?: return false
        return nowEpochMs + safetyWindowMs.coerceAtLeast(0L) >= expiry
    }

    companion object {
        const val DEFAULT_EXPIRY_SAFETY_WINDOW_MS: Long = 10_000L
        const val DEFAULT_CHUNKED_RANGE_BYTES: Long = 1_048_576L // 1 MiB
        const val MIN_CHUNKED_RANGE_BYTES: Long = 262_144L // 256 KiB
        const val MAX_CHUNKED_RANGE_BYTES: Long = 4L * 1_048_576L // 4 MiB
        const val MAX_CACHE_IDENTITY_KEY_LENGTH: Int = 160
        private const val ALLOWED_IDENTITY_KEY_PUNCT: String = "-_.:@="

        /** Trims and sanitizes an optional plugin-supplied `cacheIdentityKey` (max [MAX_CACHE_IDENTITY_KEY_LENGTH] chars). */
        fun sanitizeCacheIdentityKey(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val filtered = buildString(minOf(trimmed.length, MAX_CACHE_IDENTITY_KEY_LENGTH)) {
                for (ch in trimmed) {
                    if (length >= MAX_CACHE_IDENTITY_KEY_LENGTH) break
                    if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch in ALLOWED_IDENTITY_KEY_PUNCT) append(ch)
                }
            }
            var normalized = filtered
            while (normalized.contains("..")) normalized = normalized.replace("..", ".")
            return normalized.takeIf { it.isNotEmpty() && !it.all { ch -> ch == '.' } }
        }
    }
}

/**
 * Resolved artwork URL paired with any required HTTP request headers (e.g., `Referer`, `User-Agent`).
 */
data class ResolvedArtworkMedia(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val endpointId: String? = null,
    val expiresAtMs: Long? = null,
    val cachePolicy: StreamCachePolicy = StreamCachePolicy.ALLOW,
) {
    init {
        require(url.isNotBlank()) { "ResolvedArtworkMedia url must not be blank" }
    }
}

/**
 * Probed local device audio decoder and MediaDrm scheme capabilities forwarded to plugin
 * stream resolution hooks so plugins can select playable codecs up front.
 */
@Serializable
data class DeviceAudioCapabilities(
    val supportedMimeTypes: List<String> = emptyList(),
    val supportsDolbyAtmos: Boolean = false,
    val supportsAc3: Boolean = false,
    val supportsEac3: Boolean = false,
    val supportsAlac: Boolean = false,
    val drmSchemes: List<String> = emptyList(),
    val supportedSabrVersion: Int? = null,
    val sabrAudioContainers: List<String> = emptyList(),
)

/** Per-request stream resolution hints passed into [StreamUrlResolver] and [MusicMediaResolveSource]. */
data class StreamResolutionHints(
    val forceRefresh: Boolean = false,
    val deviceAudioCapabilities: DeviceAudioCapabilities? = null,
    val excludeCodecs: List<String> = emptyList(),
    val preferCompatibleAudio: Boolean = false,
    val sabr: SabrResolutionHints? = null,
    val purpose: StreamPurpose = StreamPurpose.PLAY,
    val networkType: StreamNetworkType = StreamNetworkType.UNKNOWN,
    val transcodeProfile: StreamTranscodeHint? = null,
    val timeOffsetSec: Int? = null,
    val estimateContentLength: Boolean = false,
) {
    /** Canonicalized lowercase MIME list used for deduplication keys and plugin wire payloads. */
    fun normalizedExcludeCodecs(): List<String> = excludeCodecs
        .asSequence().map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.distinct().sorted().toList()
}

/** Lazily resolves playable stream URLs and headers for non-Subsonic (plugin) audio sources. */
interface StreamUrlResolver {
    fun supports(serverId: ServerId): Boolean = serverId.isPluginId

    /**
     * Resolves a playable stream for [song] at [qualityTier].
     * Implementations read [Song.sourcePayloadJson] directly so the runtime never depends on Room.
     * Pass [forceRefresh] = `true` to bypass short-TTL stream URL caches (e.g. after HTTP 403/410).
     */
    suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH,
        forceRefresh: Boolean = false,
    ): ResolvedStreamMedia?

    /**
     * Resolves a playable stream for [song] at [qualityTier] with optional device capability and
     * codec-fallback [hints]. Delegates to [resolveStream] with [StreamResolutionHints.forceRefresh]
     * by default so existing implementations remain source- and binary-compatible.
     */
    suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH,
        hints: StreamResolutionHints,
    ): ResolvedStreamMedia? = resolveStream(song = song, qualityTier = qualityTier, forceRefresh = hints.forceRefresh)

    fun invalidateCachedStream(serverId: ServerId, songId: String) {}
}

/** Resolves cover/artist artwork URLs and custom HTTP headers for non-Subsonic (plugin) sources. */
interface ArtworkUrlResolver {
    fun supports(serverId: ServerId): Boolean = serverId.isPluginId
    suspend fun resolveArtwork(serverId: ServerId, coverArtId: String, sizePx: Int? = null): ResolvedArtworkMedia?
    suspend fun resolveArtworkCandidates(serverId: ServerId, coverArtId: String, sizePx: Int? = null): List<ResolvedArtworkMedia> =
        listOfNotNull(resolveArtwork(serverId, coverArtId, sizePx))
}

/** Signals active plugin playback so the isolated JS sandbox adjusts its idle keep-alive window. */
fun interface PluginSandboxKeepAlive {
    fun setPluginPlaybackActive(active: Boolean)
}
