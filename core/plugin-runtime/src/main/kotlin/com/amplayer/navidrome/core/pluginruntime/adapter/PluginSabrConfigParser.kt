package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.source.HostAccessDecision
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginSabrAudioFormat
import com.amplayer.navidrome.core.source.PluginSabrClientInfo
import com.amplayer.navidrome.core.source.PluginSabrConfig
import com.amplayer.navidrome.core.source.PluginSabrContextEntry
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.SabrResolutionHints
import java.net.URI
import java.util.Base64
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Pure validator and parser for plugin-returned SABR v1 launch configurations.
 *
 * Enforces HTTPS-only allowlisted entry URLs, bounded decoded base64 sizes, strict 64-bit unsigned
 * decimal `lastModified` parsing (distinguishing absent `null` from explicit `"0"`), and rejection
 * of disallowed sensitive/executable fields (`playerResponse`, `cookies`, `refreshToken`, `script`).
 */
internal object PluginSabrConfigParser {

    private const val MAX_JS_SAFE_INTEGER: Long = 9_007_199_254_740_991L
    private const val MAX_SHORT_STRING_CHARS: Int = 64
    private const val MAX_XTAGS_CHARS: Int = 256
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val CODECS_PARAM_REGEX = Regex("""(?i);\s*codecs\s*=\s*"?([^";]+)"?""")
    private val FORBIDDEN_KEYS: Set<String> = setOf(
        "playerresponse",
        "streamingdata",
        "cookies",
        "cookie",
        "cookieheader",
        "refreshtoken",
        "oauthrefreshtoken",
        "script",
        "eval",
        "code",
        "executable",
    )

    fun validateEntryUrl(
        rawUrl: String?,
        networkPolicy: PluginNetworkPolicy,
    ): String {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR stream requires a non-empty HTTPS url",
            )
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR stream url must use https://",
            )
        }
        val parsedUri = runCatching { URI(trimmed) }.getOrNull()
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR stream url is malformed",
            )
        if (!parsedUri.rawUserInfo.isNullOrEmpty()) {
            throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR stream url must not contain embedded userinfo credentials",
            )
        }
        val host = HostAllowlistMatcher.extractHost(trimmed)
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR stream url has an invalid host",
            )
        val decision = HostAllowlistMatcher.checkHostAccess(host, networkPolicy)
        if (decision != HostAccessDecision.ALLOWED) {
            throw PluginSourceException(
                code = PluginErrorCode.UNSUPPORTED,
                message = "SABR stream host '$host' is blocked by plugin networkPolicy ($decision)",
            )
        }
        return trimmed
    }

    fun parseConfig(element: JsonElement?): PluginSabrConfig {
        val sabrObj = element as? JsonObject
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR stream requires a valid 'sabr' configuration object",
            )
        for (key in sabrObj.keys) {
            if (key.trim().lowercase(Locale.ROOT) in FORBIDDEN_KEYS) {
                throw PluginSourceException(
                    code = PluginErrorCode.INVALID_RESPONSE,
                    message = "SABR configuration contains disallowed field '$key'",
                )
            }
        }
        if (sabrObj.bool("isLive") == true) {
            throw PluginSourceException(
                code = PluginErrorCode.UNSUPPORTED,
                message = "Live SABR streams are not supported",
            )
        }
        val version = sabrObj.int("version")
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR configuration missing 'version'",
            )
        if (version != PluginSabrConfig.SUPPORTED_VERSION) {
            throw PluginSourceException(
                code = PluginErrorCode.UNSUPPORTED,
                message = "Unsupported SABR configuration version $version (expected ${PluginSabrConfig.SUPPORTED_VERSION})",
            )
        }
        val videoId = sabrObj.str("videoId")?.trim()
            ?.takeIf { id ->
                id.isNotEmpty() &&
                    id.length <= PluginSabrConfig.MAX_VIDEO_ID_LENGTH &&
                    id.none { ch -> ch.isWhitespace() || ch.code < 0x20 || ch.code == 0x7F }
            }
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR configuration requires a valid 'videoId'",
            )
        val durationMs = parseOptionalPositiveInt64(sabrObj["durationMs"], fieldName = "sabr.durationMs")
        val rawUstreamerConfig = (
            sabrObj.str("videoPlaybackUstreamerConfigBase64")
                ?: sabrObj.str("videoPlaybackUstreamerConfig")
            )?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR configuration requires 'videoPlaybackUstreamerConfigBase64'",
            )
        val ustreamerDecoded = decodeBase64Flexible(rawUstreamerConfig)
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR 'videoPlaybackUstreamerConfigBase64' is not valid base64",
            )
        if (ustreamerDecoded.size > PluginSabrConfig.MAX_USTREAMER_CONFIG_DECODED_BYTES) {
            throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR ustreamer config exceeds ${PluginSabrConfig.MAX_USTREAMER_CONFIG_DECODED_BYTES} byte limit",
            )
        }

        val clientInfo = parseClientInfo(sabrObj["clientInfo"])
        val audioFormats = parseAudioFormats(sabrObj["audioFormats"])
        val poTokenBase64 = parseOptionalBoundedBase64(
            raw = sabrObj.str("poTokenBase64") ?: sabrObj.str("poToken"),
            maxDecodedBytes = PluginSabrConfig.MAX_PO_TOKEN_DECODED_BYTES,
            fieldName = "sabr.poTokenBase64",
        )
        val initialPlaybackCookieBase64 = parseOptionalBoundedBase64(
            raw = sabrObj.str("initialPlaybackCookieBase64") ?: sabrObj.str("playbackCookieBase64"),
            maxDecodedBytes = PluginSabrConfig.MAX_PLAYBACK_COOKIE_DECODED_BYTES,
            fieldName = "sabr.initialPlaybackCookieBase64",
        )
        val initialSabrContexts = parseInitialContexts(
            sabrObj["initialSabrContexts"] ?: sabrObj["sabrContextUpdates"] ?: sabrObj["sabrContexts"],
        )

        return PluginSabrConfig(
            version = version,
            videoId = videoId,
            durationMs = durationMs,
            videoPlaybackUstreamerConfigBase64 = rawUstreamerConfig,
            clientInfo = clientInfo,
            audioFormats = audioFormats,
            poTokenBase64 = poTokenBase64,
            initialSabrContexts = initialSabrContexts,
            initialPlaybackCookieBase64 = initialPlaybackCookieBase64,
        )
    }

    fun decodeBase64Flexible(raw: String): ByteArray? {
        val cleaned = raw.replace(WHITESPACE_REGEX, "")
        if (cleaned.isEmpty()) return null
        val standard = cleaned.replace('-', '+').replace('_', '/')
        val padded = when (standard.length % 4) {
            2 -> "$standard=="
            3 -> "$standard="
            else -> standard
        }
        return runCatching { Base64.getDecoder().decode(padded) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun parseClientInfo(element: JsonElement?): PluginSabrClientInfo {
        val obj = element as? JsonObject
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR configuration requires 'clientInfo'",
            )
        val clientName = obj.int("clientName")?.takeIf { it > 0 }
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR clientInfo requires a positive integer 'clientName'",
            )
        val clientVersion = obj.str("clientVersion")?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= MAX_SHORT_STRING_CHARS }
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR clientInfo requires a non-empty 'clientVersion'",
            )
        return PluginSabrClientInfo(
            clientName = clientName,
            clientVersion = clientVersion,
            hl = obj.str("hl")?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_SHORT_STRING_CHARS),
            deviceMake = obj.str("deviceMake")?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_SHORT_STRING_CHARS),
            deviceModel = obj.str("deviceModel")?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_SHORT_STRING_CHARS),
            osName = obj.str("osName")?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_SHORT_STRING_CHARS),
            osVersion = obj.str("osVersion")?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_SHORT_STRING_CHARS),
        )
    }

    private fun parseAudioFormats(element: JsonElement?): List<PluginSabrAudioFormat> {
        val array = element as? JsonArray
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR configuration requires a non-empty 'audioFormats' array",
            )
        if (array.isEmpty() || array.size > PluginSabrConfig.MAX_AUDIO_FORMATS) {
            throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR audioFormats must contain 1..${PluginSabrConfig.MAX_AUDIO_FORMATS} entries",
            )
        }
        return array.mapIndexed { index, item -> parseSingleAudioFormat(index, item) }
    }

    private fun parseSingleAudioFormat(index: Int, item: JsonElement): PluginSabrAudioFormat {
        val fmt = item as? JsonObject
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR audioFormats[$index] must be an object",
            )
        val itag = fmt.int("itag")?.takeIf { it > 0 }
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR audioFormats[$index] requires a positive 'itag'",
            )
        val lastModified = parseOptionalUint64Decimal(
            element = fmt["lastModified"],
            fieldName = "audioFormats[$index].lastModified",
        )
        val xtags = fmt.str("xtags")?.takeIf { it.length <= MAX_XTAGS_CHARS }
            ?: if (fmt["xtags"] != null && fmt["xtags"] !is JsonNull) {
                throw PluginSourceException(
                    code = PluginErrorCode.INVALID_RESPONSE,
                    message = "SABR audioFormats[$index].xtags exceeds $MAX_XTAGS_CHARS characters",
                )
            } else {
                ""
            }
        val rawMime = fmt.str("mimeType")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR audioFormats[$index] requires 'mimeType'",
            )
        val (containerMime, extractedCodecs) = splitMimeAndCodecs(rawMime)
        val normalizedMime = SabrResolutionHints.normalizeContainerMime(containerMime)
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR audioFormats[$index] has invalid audio container mimeType '$containerMime'",
            )
        val codecs = (fmt.str("codecs")?.trim()?.trim('"') ?: extractedCodecs)
            ?.takeIf { it.isNotEmpty() && it.length <= MAX_SHORT_STRING_CHARS }
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR audioFormats[$index] requires 'codecs'",
            )
        val bitrateBps = (fmt.int("bitrateBps") ?: fmt.int("bitrate"))?.takeIf { it > 0 }
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR audioFormats[$index] requires a positive 'bitrateBps'",
            )
        val initRangeObj = fmt["initRange"] as? JsonObject
        val indexRangeObj = fmt["indexRange"] as? JsonObject
        return PluginSabrAudioFormat(
            itag = itag,
            lastModified = lastModified,
            xtags = xtags,
            mimeType = normalizedMime,
            codecs = codecs,
            bitrateBps = bitrateBps,
            averageBitrateBps = (fmt.int("averageBitrateBps") ?: fmt.int("averageBitrate"))?.takeIf { it > 0 },
            sampleRateHz = (fmt.int("sampleRateHz") ?: fmt.int("audioSampleRate"))?.takeIf { it > 0 },
            channels = (fmt.int("channels") ?: fmt.int("audioChannels"))?.takeIf { it > 0 },
            approxDurationMs = parseOptionalPositiveInt64(
                fmt["approxDurationMs"],
                fieldName = "audioFormats[$index].approxDurationMs",
            ),
            audioQuality = fmt.str("audioQuality")?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_SHORT_STRING_CHARS),
            language = fmt.str("language")?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_SHORT_STRING_CHARS),
            audioTrackId = fmt.str("audioTrackId")?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_SHORT_STRING_CHARS),
            audioTrackDisplayName = fmt.str("audioTrackDisplayName")?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_SHORT_STRING_CHARS),
            isOriginal = fmt.bool("isOriginal"),
            isDefault = fmt.bool("isDefault") ?: fmt.bool("isDefaultAudioTrack"),
            isDrc = fmt.bool("isDrc") ?: false,
            isVb = fmt.bool("isVb") ?: false,
            loudnessDb = fmt.double("loudnessDb")?.takeIf { it.isFinite() },
            contentLengthBytes = parseOptionalNonNegativeInt64(
                fmt["contentLengthBytes"] ?: fmt["contentLength"],
                fieldName = "audioFormats[$index].contentLengthBytes",
            ),
            initRangeStart = parseOptionalNonNegativeInt64(
                fmt["initRangeStart"] ?: initRangeObj?.get("start"),
                fieldName = "audioFormats[$index].initRangeStart",
            ),
            initRangeEnd = parseOptionalNonNegativeInt64(
                fmt["initRangeEnd"] ?: initRangeObj?.get("end"),
                fieldName = "audioFormats[$index].initRangeEnd",
            ),
            indexRangeStart = parseOptionalNonNegativeInt64(
                fmt["indexRangeStart"] ?: indexRangeObj?.get("start"),
                fieldName = "audioFormats[$index].indexRangeStart",
            ),
            indexRangeEnd = parseOptionalNonNegativeInt64(
                fmt["indexRangeEnd"] ?: indexRangeObj?.get("end"),
                fieldName = "audioFormats[$index].indexRangeEnd",
            ),
        )
    }

    private fun parseInitialContexts(element: JsonElement?): List<PluginSabrContextEntry> {
        if (element == null || element is JsonNull) return emptyList()
        val array = element as? JsonArray
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR initialSabrContexts must be an array",
            )
        if (array.size > PluginSabrConfig.MAX_INITIAL_SABR_CONTEXTS) {
            throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR initialSabrContexts exceeds max ${PluginSabrConfig.MAX_INITIAL_SABR_CONTEXTS} entries",
            )
        }
        return array.mapIndexed { index, item ->
            val obj = item as? JsonObject
                ?: throw PluginSourceException(
                    code = PluginErrorCode.INVALID_RESPONSE,
                    message = "SABR initialSabrContexts[$index] must be an object",
                )
            val type = obj.int("type")?.takeIf { it > 0 }
                ?: throw PluginSourceException(
                    code = PluginErrorCode.INVALID_RESPONSE,
                    message = "SABR initialSabrContexts[$index] requires a positive 'type'",
                )
            val rawValue = (obj.str("valueBase64") ?: obj.str("value"))?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw PluginSourceException(
                    code = PluginErrorCode.INVALID_RESPONSE,
                    message = "SABR initialSabrContexts[$index] requires non-empty 'valueBase64'",
                )
            val decoded = decodeBase64Flexible(rawValue)
                ?: throw PluginSourceException(
                    code = PluginErrorCode.INVALID_RESPONSE,
                    message = "SABR initialSabrContexts[$index].valueBase64 is not valid base64",
                )
            if (decoded.size > PluginSabrConfig.MAX_SABR_CONTEXT_DECODED_BYTES) {
                throw PluginSourceException(
                    code = PluginErrorCode.INVALID_RESPONSE,
                    message = "SABR initialSabrContexts[$index].valueBase64 exceeds ${PluginSabrConfig.MAX_SABR_CONTEXT_DECODED_BYTES} byte limit",
                )
            }
            PluginSabrContextEntry(
                type = type,
                valueBase64 = rawValue,
                sendByDefault = obj.bool("sendByDefault") ?: true,
            )
        }
    }

    private fun parseOptionalBoundedBase64(
        raw: String?,
        maxDecodedBytes: Int,
        fieldName: String,
    ): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val decoded = decodeBase64Flexible(trimmed)
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "$fieldName is not valid base64",
            )
        if (decoded.size > maxDecodedBytes) {
            throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "$fieldName exceeds $maxDecodedBytes byte limit",
            )
        }
        return trimmed
    }

    private fun parseOptionalUint64Decimal(element: JsonElement?, fieldName: String): String? {
        if (element == null || element is JsonNull) return null
        val prim = element as? JsonPrimitive
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "$fieldName must be an unsigned 64-bit decimal string",
            )
        if (prim.isString) {
            val text = prim.content.trim()
            if (!PluginSabrAudioFormat.isValidUint64Decimal(text)) {
                throw PluginSourceException(
                    code = PluginErrorCode.INVALID_RESPONSE,
                    message = "$fieldName must be a valid unsigned 64-bit decimal string",
                )
            }
            return text
        }
        val raw = prim.content.trim()
        if (raw.isEmpty() || !raw.all { it in '0'..'9' }) {
            throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "$fieldName must be a valid unsigned 64-bit decimal integer or string",
            )
        }
        val safeVal = raw.toLongOrNull()
        if (safeVal == null || safeVal < 0L || safeVal > MAX_JS_SAFE_INTEGER) {
            throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "$fieldName exceeding JS safe integer range must be passed as a decimal string",
            )
        }
        return raw
    }

    private fun parseOptionalPositiveInt64(element: JsonElement?, fieldName: String): Long? {
        val value = parseOptionalNonNegativeInt64(element, fieldName) ?: return null
        if (value <= 0L) {
            throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "$fieldName must be positive",
            )
        }
        return value
    }

    private fun parseOptionalNonNegativeInt64(element: JsonElement?, fieldName: String): Long? {
        if (element == null || element is JsonNull) return null
        val prim = element as? JsonPrimitive
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "$fieldName must be a non-negative integer",
            )
        val raw = prim.content.trim()
        val parsed = if (raw.isNotEmpty() && raw.all { it in '0'..'9' }) raw.toLongOrNull() else null
        if (parsed == null || parsed < 0L) {
            throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "$fieldName must be a non-negative 64-bit integer",
            )
        }
        return parsed
    }

    private fun splitMimeAndCodecs(rawMime: String): Pair<String, String?> {
        val base = rawMime.substringBefore(';').trim()
        if (!rawMime.contains(';')) return base to null
        val match = CODECS_PARAM_REGEX.find(rawMime)
        val codecs = match?.groupValues?.getOrNull(1)?.trim()?.trim('"')?.takeIf { it.isNotEmpty() }
        return base to codecs
    }
}
