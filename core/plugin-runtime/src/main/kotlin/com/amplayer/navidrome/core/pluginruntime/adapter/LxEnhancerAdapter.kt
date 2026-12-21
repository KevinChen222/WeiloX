package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.http.PluginTrafficPriority
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginBundleDigest
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamCachePolicy
import java.util.Locale
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

data class LxScriptHeader(
    val name: String? = null,
    val description: String? = null,
    val version: String? = null,
    val author: String? = null,
    val homepage: String? = null,
    val minHostVersion: String? = null,
)

/**
 * Adapter for optional LX Music v2.0+ (`globalThis.lx`) stream-URL enhancer scripts.
 *
 * Attachable to any primary MusicFree source to resolve high-quality stream URLs (and optional
 * lyrics/artwork) via `lx.on(EVENT_NAMES.request, ({ source, action, info }) => ...)` while
 * falling back cleanly to the primary plugin if the enhancer fails or declines the track.
 */
class LxEnhancerAdapter(
    private val jsEngine: PluginJsEngine,
    private val limits: PluginWatchdogLimits = PluginWatchdogLimits(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val encryptedStorage: PluginEncryptedStorage? = null,
    private val languageProvider: () -> String = { MusicFreePluginAdapter.currentHostLanguageTag() },
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun resolveStream(
        enhancerInfo: PluginLxEnhancerInfo,
        scriptCode: String,
        song: Song,
        qualityTier: AudioQualityTier,
        defaultAudioByteCachePolicy: StreamCachePolicy = StreamCachePolicy.ALLOW,
        codeBundle: PluginCodeBundle? = null,
        userVariables: Map<String, String> = emptyMap(),
    ): ResolvedStreamMedia? {
        val payloadObj = parsePayload(song.sourcePayloadJson)
        val sourceKey = resolveTargetSourceKey(enhancerInfo, payloadObj) ?: return null
        val supportedTiers = enhancerInfo.supportedQualitiesBySource[sourceKey].orEmpty()
        val effectiveTier = selectEffectiveTier(qualityTier, supportedTiers)
        val effectiveScriptCode = codeBundle?.entryCode ?: scriptCode
        val header = parseHeader(effectiveScriptCode)
        val userVariablesJson = if (userVariables.isEmpty()) "{}" else json.encodeToString(userVariables)

        val infoJson = buildJsonObject {
            put("type", JsonPrimitive(effectiveTier.lxMusicKey))
            put("musicInfo", buildLxMusicInfo(song, payloadObj, sourceKey))
        }

        val startNanos = System.nanoTime()
        val eval = jsEngine.evaluate(
            PluginJsEvalRequest(
                pluginId = enhancerInfo.pluginId,
                mode = PluginEvalMode.CALL_LX_REQUEST,
                scriptCode = effectiveScriptCode,
                userVariablesJson = userVariablesJson,
                storageJson = encryptedStorage?.getSnapshotJson(enhancerInfo.pluginId) ?: "{}",
                language = languageProvider(),
                lxSourceKey = sourceKey,
                lxAction = "musicUrl",
                lxInfoJson = json.encodeToString(JsonObject.serializer(), infoJson),
                lxScriptInfoJson = encodeScriptInfo(header),
                entryModulePath = codeBundle?.entryModulePath,
                packageModules = codeBundle?.packageModules.orEmpty(),
                packageLocalesJson = codeBundle?.packageLocalesJson,
                limits = limits,
                codeSha256 = resolveBundleSha256(effectiveScriptCode, codeBundle),
                priority = PluginTrafficPriority.HIGH,
            ),
        )
        val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
        runSuspendCatching { encryptedStorage?.applyPatchJson(enhancerInfo.pluginId, eval.storagePatchJson) }
        if (!eval.ok || eval.resultJson.isNullOrBlank()) {
            diagnosticLogger.log(
                level = if (eval.ok) PluginLogLevel.WARN else PluginLogLevel.ERROR,
                category = PluginLogCategory.SANDBOX,
                pluginId = enhancerInfo.pluginId,
                event = "lx_musicUrl_failed",
                message = "lx.request(musicUrl) failed (${durationMs}ms): ${eval.errorMessage ?: "empty result"}",
                detail = "source=$sourceKey tier=${effectiveTier.wireKey} code=${eval.errorCode ?: "EMPTY"}",
            )
            return null
        }
        diagnosticLogger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.SANDBOX,
            pluginId = enhancerInfo.pluginId,
            event = "lx_musicUrl_ok",
            message = "lx.request(musicUrl) completed (${durationMs}ms)",
            detail = "source=$sourceKey tier=${effectiveTier.wireKey}",
        )

        val parsed = runSuspendCatching { json.parseToJsonElement(eval.resultJson) }.getOrNull() ?: return null
        return when (parsed) {
            is JsonPrimitive -> {
                val url = MusicFreePluginAdapter.normalizeHttpUrl(parsed.contentOrNull) ?: return null
                ResolvedStreamMedia(
                    uri = url,
                    expiresAtMs = clockMs() + DEFAULT_LX_STREAM_TTL_MS,
                    actualQuality = effectiveTier,
                    isPreview = false,
                    cachePolicy = StreamCachePolicy.NO_STORE,
                    audioByteCachePolicy = defaultAudioByteCachePolicy,
                )
            }
            is JsonObject -> {
                val url = MusicFreePluginAdapter.normalizeHttpUrl(parsed.str("url")) ?: return null
                val headers = MusicFreePluginAdapter.parseStringMap(parsed["headers"] as? JsonObject)
                val actualTier = AudioQualityTier.fromWireKey(parsed.str("type") ?: parsed.str("quality"))
                    ?: effectiveTier
                val expiresInSec = parsed.long("expiresInSec")
                val expiresAtMs = if (expiresInSec != null && expiresInSec > 0L) {
                    clockMs() + expiresInSec * 1_000L
                } else {
                    clockMs() + DEFAULT_LX_STREAM_TTL_MS
                }
                val bitrateBps = (parsed.int("bitrateBps") ?: parsed.int("bitrate") ?: parsed.int("br")
                    ?: parsed.int("bitrateKbps")?.takeIf { it > 0 }?.times(1_000))
                    ?.takeIf { it > 0 }
                val sampleRateHz = (parsed.int("sampleRateHz") ?: parsed.int("sampleRate") ?: parsed.int("sr"))
                    ?.takeIf { it > 0 }
                val bitDepth = (parsed.int("bitDepth") ?: parsed.int("bitsPerSample"))
                    ?.takeIf { it > 0 }
                val isPreview = parsed.bool("isPreview") ?: false
                val effectiveUrlPolicy = if (isPreview) {
                    StreamCachePolicy.NO_STORE
                } else {
                    StreamCachePolicy.fromWireKey(
                        parsed.str("cacheControl") ?: parsed.str("urlCachePolicy"),
                    ) ?: StreamCachePolicy.NO_STORE
                }
                val effectiveAudioBytePolicy = if (isPreview) {
                    StreamCachePolicy.NO_STORE
                } else {
                    StreamCachePolicy.fromWireKey(
                        parsed.str("audioByteCachePolicy"),
                    ) ?: defaultAudioByteCachePolicy
                }
                val preferChunkedRange = parsed.bool("preferChunkedRange")
                val chunkSizeBytes = parsed.long("chunkSizeBytes")?.takeIf { it > 0L }
                ResolvedStreamMedia(
                    uri = url,
                    headers = headers,
                    expiresAtMs = expiresAtMs,
                    actualQuality = actualTier,
                    isPreview = isPreview,
                    cachePolicy = effectiveUrlPolicy,
                    mimeType = parsed.str("mimeType"),
                    bitrateBps = bitrateBps,
                    sampleRateHz = sampleRateHz,
                    bitDepth = bitDepth,
                    audioByteCachePolicy = effectiveAudioBytePolicy,
                    preferChunkedRange = preferChunkedRange,
                    chunkSizeBytes = chunkSizeBytes,
                )
            }
            else -> null
        }
    }

    suspend fun fetchLyrics(
        enhancerInfo: PluginLxEnhancerInfo,
        scriptCode: String,
        song: Song,
        codeBundle: PluginCodeBundle? = null,
        userVariables: Map<String, String> = emptyMap(),
    ): PluginRawLyrics? {
        val payloadObj = parsePayload(song.sourcePayloadJson)
        val sourceKey = resolveTargetSourceKey(enhancerInfo, payloadObj) ?: return null
        val effectiveScriptCode = codeBundle?.entryCode ?: scriptCode
        val header = parseHeader(effectiveScriptCode)
        val userVariablesJson = if (userVariables.isEmpty()) "{}" else json.encodeToString(userVariables)
        val infoJson = buildJsonObject {
            put("musicInfo", buildLxMusicInfo(song, payloadObj, sourceKey))
        }
        val startNanos = System.nanoTime()
        val eval = jsEngine.evaluate(
            PluginJsEvalRequest(
                pluginId = enhancerInfo.pluginId,
                mode = PluginEvalMode.CALL_LX_REQUEST,
                scriptCode = effectiveScriptCode,
                userVariablesJson = userVariablesJson,
                storageJson = encryptedStorage?.getSnapshotJson(enhancerInfo.pluginId) ?: "{}",
                language = languageProvider(),
                lxSourceKey = sourceKey,
                lxAction = "lyric",
                lxInfoJson = json.encodeToString(JsonObject.serializer(), infoJson),
                lxScriptInfoJson = encodeScriptInfo(header),
                entryModulePath = codeBundle?.entryModulePath,
                packageModules = codeBundle?.packageModules.orEmpty(),
                packageLocalesJson = codeBundle?.packageLocalesJson,
                limits = limits,
                codeSha256 = resolveBundleSha256(effectiveScriptCode, codeBundle),
                priority = PluginTrafficPriority.NORMAL,
            ),
        )
        val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
        runSuspendCatching { encryptedStorage?.applyPatchJson(enhancerInfo.pluginId, eval.storagePatchJson) }
        if (!eval.ok || eval.resultJson.isNullOrBlank()) {
            if (!eval.ok) {
                diagnosticLogger.log(
                    level = PluginLogLevel.WARN,
                    category = PluginLogCategory.SANDBOX,
                    pluginId = enhancerInfo.pluginId,
                    event = "lx_lyric_failed",
                    message = "lx.request(lyric) failed (${durationMs}ms): ${eval.errorMessage ?: "error"}",
                    detail = "source=$sourceKey code=${eval.errorCode ?: "JS_ERROR"}",
                )
            }
            return null
        }
        val obj = runSuspendCatching { json.parseToJsonElement(eval.resultJson) }.getOrNull() as? JsonObject
            ?: return null
        val lyrics = PluginRawLyrics(
            rawLrc = obj.str("lyric") ?: obj.str("rawLrc"),
            translation = obj.str("tlyric") ?: obj.str("translation"),
            rawYrc = obj.str("lxlyric") ?: obj.str("rawYrc"),
            sourceLabel = enhancerInfo.name,
            lines = MusicFreePluginAdapter.parseStructuredLyricLines(obj["lines"]),
        )
        return lyrics.takeUnless { it.isEmpty }
    }

    private fun buildLxMusicInfo(
        song: Song,
        payload: JsonObject?,
        sourceKey: String,
    ): JsonObject {
        val songmid = payload?.str("songmid")
            ?: payload?.str("mid")
            ?: payload?.str("bvid")
            ?: song.id
        val hash = payload?.str("hash") ?: ""
        val strMediaMid = payload?.str("strMediaMid") ?: payload?.str("media_mid") ?: songmid
        val totalSec = (song.durationMs / 1_000L).coerceAtLeast(0L)
        val interval = "%02d:%02d".format(Locale.ROOT, totalSec / 60L, totalSec % 60L)

        return buildJsonObject {
            put("id", JsonPrimitive(song.id))
            put("songmid", JsonPrimitive(songmid))
            put("hash", JsonPrimitive(hash))
            put("strMediaMid", JsonPrimitive(strMediaMid))
            put("name", JsonPrimitive(song.title))
            put("singer", JsonPrimitive(song.displayArtist))
            put("albumName", JsonPrimitive(song.albumTitle.orEmpty()))
            put("albumId", JsonPrimitive(song.albumId.orEmpty()))
            put("interval", JsonPrimitive(interval))
            put("source", JsonPrimitive(sourceKey))
            put(
                "meta",
                buildJsonObject {
                    put("songId", JsonPrimitive(song.id))
                    put("albumName", JsonPrimitive(song.albumTitle.orEmpty()))
                    song.coverArtId?.let { put("picUrl", JsonPrimitive(it)) }
                    if (payload != null) {
                        put("rawPayload", payload)
                    }
                },
            )
        }
    }

    private fun resolveTargetSourceKey(
        enhancerInfo: PluginLxEnhancerInfo,
        payload: JsonObject?,
    ): String? {
        val supported = enhancerInfo.supportedSourceKeys
        val explicitHint = (payload?.str("lxSource") ?: payload?.str("source"))
            ?.trim()
            ?.lowercase(Locale.ROOT)
        if (!explicitHint.isNullOrEmpty()) {
            return if (supported.isEmpty() || explicitHint in supported) {
                explicitHint
            } else {
                null
            }
        }
        return supported.firstOrNull { it != "local" } ?: supported.firstOrNull() ?: "local"
    }

    private fun selectEffectiveTier(
        requested: AudioQualityTier,
        supported: List<AudioQualityTier>,
    ): AudioQualityTier {
        if (supported.isEmpty() || requested in supported) return requested
        val descending = listOf(
            AudioQualityTier.HI_RES,
            AudioQualityTier.LOSSLESS,
            AudioQualityTier.HIGH,
            AudioQualityTier.STANDARD,
            AudioQualityTier.LOW,
        )
        val startIdx = descending.indexOf(requested).coerceAtLeast(0)
        for (i in startIdx until descending.size) {
            if (descending[i] in supported) return descending[i]
        }
        return supported.last()
    }

    private fun parsePayload(payloadJson: String?): JsonObject? {
        if (payloadJson.isNullOrBlank()) return null
        return runCatching { json.parseToJsonElement(payloadJson).jsonObject }.getOrNull()
    }

    private fun resolveBundleSha256(effectiveScriptCode: String, codeBundle: PluginCodeBundle?): String =
        codeBundle?.effectiveCodeSha256 ?: PluginBundleDigest.compute(
            scriptCode = effectiveScriptCode,
            entryModulePath = null,
            packageModules = emptyMap(),
        )

    private fun encodeScriptInfo(header: LxScriptHeader): String =
        json.encodeToString(
            buildJsonObject {
                put("name", JsonPrimitive(header.name.orEmpty()))
                put("description", JsonPrimitive(header.description.orEmpty()))
                put("version", JsonPrimitive(header.version.orEmpty()))
                put("author", JsonPrimitive(header.author.orEmpty()))
                put("homepage", JsonPrimitive(header.homepage.orEmpty()))
            },
        )

    companion object {
        private const val DEFAULT_LX_STREAM_TTL_MS: Long = 10 * 60 * 1000L
        private val HEADER_BLOCK_REGEX = Regex("""/\*\*?!?([\s\S]*?)\*/""")
        private val HEADER_TAG_REGEX = Regex("""@(\w+)\s+([^\r\n]+)""")

        fun parseHeader(scriptCode: String): LxScriptHeader {
            val block = HEADER_BLOCK_REGEX.find(scriptCode.take(4096))?.groupValues?.getOrNull(1)
                ?: return LxScriptHeader()
            val map = HashMap<String, String>()
            HEADER_TAG_REGEX.findAll(block).forEach { match ->
                val tag = match.groupValues[1].trim().lowercase(Locale.ROOT)
                val value = match.groupValues[2].trim().trimStart('*').trim()
                if (value.isNotEmpty() && tag !in map) {
                    map[tag] = value
                }
            }
            return LxScriptHeader(
                name = map["name"],
                description = map["description"],
                version = map["version"],
                author = map["author"],
                homepage = map["homepage"],
                minHostVersion = map["minhostversion"] ?: map["minappversion"],
            )
        }
    }
}
