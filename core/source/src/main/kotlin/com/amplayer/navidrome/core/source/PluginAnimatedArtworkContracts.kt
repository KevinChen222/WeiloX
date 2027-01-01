package com.amplayer.navidrome.core.source

import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * Provenance classification for an animated album artwork asset resolved by the host or a plugin.
 */
@Serializable
enum class AnimatedArtworkSourceKind(val wireKey: String) {
    /** Hosted natively alongside the music server's album catalog (e.g. Navidrome / OpenSubsonic). */
    NATIVE_SERVER("native_server"),

    /** Local video file located beside the album tracks on device storage (zero network). */
    LOCAL_SIDECAR("local_sidecar"),

    /** Resolved through an opt-in third-party plugin or user-configured external metadata endpoint. */
    PLUGIN_EXTERNAL("plugin_external");

    companion object {
        fun fromWireKey(raw: String?): AnimatedArtworkSourceKind? {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull {
                it.wireKey == normalized || it.name.equals(normalized, ignoreCase = true)
            }
        }
    }
}

/**
 * Immutable descriptor returned by [AnimatedArtworkFacet.getAnimatedArtwork], local sidecar
 * scanners, or opt-in external metadata resolvers for Apple Music-style animated album artwork.
 *
 * URLs must be either `http://` / `https://` for remote/plugin assets or `file://` / `content://`
 * for [AnimatedArtworkSourceKind.LOCAL_SIDECAR] assets.
 */
@Serializable
data class PluginAnimatedArtworkSpec(
    val squareVideoUrl: String? = null,
    val tallVideoUrl: String? = null,
    val aspectRatio: Float? = null,
    val mimeType: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val previewFrameUrl: String? = null,
    val cacheControl: String? = null,
    val sourceKind: AnimatedArtworkSourceKind = AnimatedArtworkSourceKind.NATIVE_SERVER,
) {
    /** True when at least one non-blank playable video URL (square or tall) is present. */
    val hasPlayableVideo: Boolean
        get() = !squareVideoUrl.isNullOrBlank() || !tallVideoUrl.isNullOrBlank()

    /**
     * Selects the preferred video URL for a target layout:
     * - [preferTall] `true` (portrait hero / full-bleed stages) prefers [tallVideoUrl], falling
     *   back to [squareVideoUrl].
     * - [preferTall] `false` prefers [squareVideoUrl], falling back to [tallVideoUrl].
     */
    fun preferredVideoUrl(preferTall: Boolean): String? = if (preferTall) {
        tallVideoUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: squareVideoUrl?.trim()?.takeIf { it.isNotEmpty() }
    } else {
        squareVideoUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: tallVideoUrl?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Returns whether host disk caching in `cacheDir/animated_artwork_cache` is permitted.
     * Local sidecar files are already on disk; remote streams honor `no-store` / `no_store`.
     */
    val allowsDiskCache: Boolean
        get() {
            if (sourceKind == AnimatedArtworkSourceKind.LOCAL_SIDECAR) return false
            val policy = cacheControl?.trim()?.lowercase(Locale.ROOT) ?: return true
            return policy != "no-store" && policy != "no_store"
        }

    /** True when the preferred playable URL is an `http://` or `https://` remote resource. */
    fun isRemoteAsset(preferTall: Boolean = true): Boolean {
        val url = preferredVideoUrl(preferTall) ?: return false
        return url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
    }

    /** Normalized finite positive aspect ratio (`width / height`), or `null` when unspecified. */
    val normalizedAspectRatio: Float?
        get() = aspectRatio?.takeIf { it.isFinite() && it in MIN_ASPECT_RATIO..MAX_ASPECT_RATIO }

    companion object {
        const val MIN_ASPECT_RATIO: Float = 0.25f
        const val MAX_ASPECT_RATIO: Float = 4.0f

        /** In priority order, shared by plugin results and external artwork metadata. */
        val SQUARE_VIDEO_URL_KEYS = listOf("squareVideoUrl", "squareUrl", "square_url", "url")
        val TALL_VIDEO_URL_KEYS = listOf("tallVideoUrl", "tallUrl", "url_tall", "tall_url", "portraitVideoUrl")

        /** Canonical local album-directory sidecar filenames scanned in priority order. */
        val LOCAL_SIDECAR_FILENAMES: List<String> = listOf(
            "animated_cover.mp4",
            "cover_animated.mp4",
            "motion.mp4",
            "cover.mp4",
            "cover.mov",
        )

        /** Infers a video MIME type from a filename or URL path extension when unspecified. */
        fun inferMimeTypeFromUrl(url: String?): String? {
            val clean = url?.substringBefore('?')?.substringBefore('#')?.trim()?.lowercase(Locale.ROOT)
                ?: return null
            return when {
                clean.endsWith(".m3u8") -> "application/x-mpegURL"
                clean.endsWith(".mp4") || clean.endsWith(".m4v") -> "video/mp4"
                clean.endsWith(".mov") -> "video/quicktime"
                clean.endsWith(".webm") -> "video/webm"
                else -> null
            }
        }
    }
}
