package com.amplayer.navidrome.core.subsonic

import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Normalizes harmless, unsigned image CDN URL variations for `plugin:*` cover cache keys so the
 * same cover image referenced across search, home, playlists, details, and source switches maps
 * to a single disk and memory cache entry.
 *
 * Rules:
 * - Non-HTTP(S) opaque IDs are returned trimmed and unchanged.
 * - URLs containing authentication or signature query parameters (`token`, `sig`, `sign`,
 *   `expires`, `auth`, `key`, `policy`, etc.) are preserved verbatim to avoid breaking signed CDN
 *   URLs or collapsing distinct scoped assets.
 * - For unsigned HTTP(S) URLs, normalizes `http://` -> `https://` (dropping default port `:80`),
 *   strips fragments and common pure-resize query parameters (`param`, `imageView`, `thumbnail`,
 *   `w`, `h`, `size`, etc.), and canonically sorts any remaining query parameters.
 */
internal object PluginCoverKeyNormalizer {

    private val AUTH_OR_SIGNATURE_PARAM_NAMES = setOf(
        "token",
        "sig",
        "sign",
        "signature",
        "expires",
        "expire",
        "exp",
        "auth",
        "auth_key",
        "key",
        "policy",
        "wssecret",
        "wstime",
        "access_token",
        "apikey",
        "api_key",
        "hdnts",
        "hmac",
        "mac",
        "nonce",
        "secret",
        "credential",
        "x-amz-signature",
        "x-amz-credential",
        "x-amz-security-token",
        "x-oss-signature",
        "x-oss-accesskeyid",
        "x-cos-signature",
        "q-signature",
        "q-sign-time",
    )

    private val AUTH_PARAM_SUBSTRINGS = listOf(
        "token",
        "sign",
        "sig",
        "auth",
        "expire",
        "policy",
        "secret",
        "credential",
    )

    private val RESIZE_PARAM_NAMES = setOf(
        "param",
        "imageview",
        "imageview2",
        "imagemogr2",
        "thumbnail",
        "w",
        "h",
        "width",
        "height",
        "size",
        "resize",
        "quality",
        "q",
        "dpr",
        "scale",
        "x-oss-process",
    )

    private val SIZE_TEMPLATE_REGEX = Regex("""(?i)(\{size\}|%7bsize%7d)""")

    /**
     * Substitutes `{size}` and percent-encoded `%7Bsize%7D` placeholders in a plugin cover URL
     * with the target pixel dimension (defaulting to [CoverArtworkCache.DETAIL_SIZE_PX]).
     */
    fun substituteSizeTemplate(rawUrl: String, sizePx: Int?): String {
        if (!containsSizeTemplate(rawUrl)) return rawUrl
        val resolvedSize = (sizePx?.takeIf { it > 0 } ?: CoverArtworkCache.DETAIL_SIZE_PX).toString()
        return SIZE_TEMPLATE_REGEX.replace(rawUrl, resolvedSize)
    }

    fun containsSizeTemplate(rawUrl: String): Boolean =
        rawUrl.contains("{size}", ignoreCase = true) ||
            rawUrl.contains("%7bsize%7d", ignoreCase = true)

    fun normalize(coverArtId: String): String {
        val trimmed = coverArtId.trim()
        if (trimmed.isEmpty()) return trimmed
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val parsed = trimmed.toHttpUrlOrNull() ?: return trimmed
        val querySize = parsed.querySize
        for (i in 0 until querySize) {
            val lowerName = parsed.queryParameterName(i).trim().lowercase(Locale.ROOT)
            if (isAuthOrSignatureParam(lowerName)) {
                return trimmed
            }
        }

        val builder = parsed.newBuilder().fragment(null)
        if (parsed.scheme.equals("http", ignoreCase = true)) {
            builder.scheme("https")
            if (parsed.port == 80) {
                builder.port(443)
            }
        }

        if (querySize > 0) {
            val kept = ArrayList<Pair<String, String?>>(querySize)
            for (i in 0 until querySize) {
                val rawName = parsed.queryParameterName(i)
                val rawValue = parsed.queryParameterValue(i)
                val lowerName = rawName.trim().lowercase(Locale.ROOT)
                if (lowerName in RESIZE_PARAM_NAMES) continue
                if (rawValue != null && containsSizeTemplate(rawValue)) continue
                kept += rawName to rawValue
            }
            builder.query(null)
            kept
                .sortedWith(compareBy<Pair<String, String?>>({ it.first }, { it.second.orEmpty() }))
                .forEach { (name, value) ->
                    builder.addQueryParameter(name, value)
                }
        }
        val built = builder.build().toString()
        // Canonicalize percent-encoding casing for path-level `{size}` templates so `{size}`,
        // `%7Bsize%7D`, and `%7bsize%7d` collapse to one key while CoverArtworkKey still partitions
        // each requested `sizePx` and `original` (`sizePx == null`) separately.
        return if (containsSizeTemplate(built)) {
            SIZE_TEMPLATE_REGEX.replace(built, "%7Bsize%7D")
        } else {
            built
        }
    }

    private fun isAuthOrSignatureParam(lowerName: String): Boolean {
        if (lowerName in AUTH_OR_SIGNATURE_PARAM_NAMES) return true
        return AUTH_PARAM_SUBSTRINGS.any { token -> lowerName.contains(token) }
    }
}
