package com.amplayer.navidrome.core.pluginruntime.media

import android.media.MediaCodecList
import android.media.MediaDrm
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.SabrResolutionHints
import java.util.Locale
import java.util.UUID

private const val AUDIO_MIME_PREFIX = "audio/"
private const val MIME_AUDIO_AAC = "audio/mp4a-latm"
private const val MIME_AUDIO_OPUS = "audio/opus"
private const val MIME_AUDIO_AC3 = "audio/ac3"
private const val MIME_AUDIO_EAC3 = "audio/eac3"
private const val MIME_AUDIO_EAC3_JOC = "audio/eac3-joc"
private const val MIME_AUDIO_ALAC = "audio/alac"

/**
 * Normalizes probed decoder MIME types and supported MediaDrm scheme keys into a deterministic
 * [DeviceAudioCapabilities] snapshot without requiring the Android framework.
 */
fun buildDeviceAudioCapabilities(
    decoderMimeTypes: Iterable<String>,
    supportedDrmSchemes: Iterable<String>,
): DeviceAudioCapabilities {
    val normalizedMimes = decoderMimeTypes
        .asSequence()
        .map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.startsWith(AUDIO_MIME_PREFIX) && it.length > AUDIO_MIME_PREFIX.length }
        .distinct()
        .sorted()
        .toList()
    val mimeSet = normalizedMimes.toHashSet()
    val normalizedDrmSchemes = supportedDrmSchemes
        .asSequence()
        .mapNotNull { PluginDrmScheme.fromWireKey(it)?.wireKey }
        .distinct()
        .sorted()
        .toList()
    val sabrAudioContainers = buildList {
        if (MIME_AUDIO_AAC in mimeSet) add(SabrResolutionHints.CONTAINER_AUDIO_MP4)
        if (MIME_AUDIO_OPUS in mimeSet) add(SabrResolutionHints.CONTAINER_AUDIO_WEBM)
    }
    return DeviceAudioCapabilities(
        supportedMimeTypes = normalizedMimes,
        supportsDolbyAtmos = MIME_AUDIO_EAC3_JOC in mimeSet || MIME_AUDIO_EAC3 in mimeSet,
        supportsAc3 = MIME_AUDIO_AC3 in mimeSet,
        supportsEac3 = MIME_AUDIO_EAC3 in mimeSet,
        supportsAlac = MIME_AUDIO_ALAC in mimeSet,
        drmSchemes = normalizedDrmSchemes,
        supportedSabrVersion = if (sabrAudioContainers.isNotEmpty()) {
            SabrResolutionHints.SUPPORTED_VERSION
        } else {
            null
        },
        sabrAudioContainers = sabrAudioContainers,
    )
}

/**
 * Provides the local device's audio decoder and MediaDrm capabilities for plugin stream resolution.
 */
fun interface DeviceAudioCapabilitiesProvider {
    operator fun invoke(): DeviceAudioCapabilities
}

/**
 * Lazily probes standard Android [MediaCodecList] audio decoders and [MediaDrm] crypto schemes
 * once per process and caches the resulting [DeviceAudioCapabilities] in memory.
 */
class AndroidDeviceAudioCapabilitiesProvider(
    private val codecMimeTypesProbe: () -> Iterable<String> = ::probeAndroidDecoderMimeTypes,
    private val drmSchemesProbe: () -> Iterable<String> = ::probeAndroidDrmSchemes,
) : DeviceAudioCapabilitiesProvider {

    private val cachedCapabilities: DeviceAudioCapabilities by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val decoderMimes = runCatching { codecMimeTypesProbe() }.getOrDefault(emptyList())
        val drmSchemes = runCatching { drmSchemesProbe() }.getOrDefault(emptyList())
        buildDeviceAudioCapabilities(
            decoderMimeTypes = decoderMimes,
            supportedDrmSchemes = drmSchemes,
        )
    }

    override fun invoke(): DeviceAudioCapabilities = cachedCapabilities

    companion object {
        val WIDEVINE_UUID: UUID = UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed")
        val CLEARKEY_UUID: UUID = UUID.fromString("e2719d58-a985-b3c9-781a-b030af78d30e")

        internal fun probeAndroidDecoderMimeTypes(): List<String> = runCatching {
            val codecInfos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.orEmpty()
            buildList {
                for (info in codecInfos) {
                    if (info == null || info.isEncoder) continue
                    val supportedTypes = runCatching { info.supportedTypes }.getOrNull().orEmpty()
                    for (mime in supportedTypes) {
                        if (!mime.isNullOrBlank()) {
                            add(mime)
                        }
                    }
                }
            }
        }.getOrDefault(emptyList())

        internal fun probeAndroidDrmSchemes(): List<String> = buildList {
            if (runCatching { MediaDrm.isCryptoSchemeSupported(WIDEVINE_UUID) }.getOrDefault(false)) {
                add(PluginDrmScheme.WIDEVINE.wireKey)
            }
            if (runCatching { MediaDrm.isCryptoSchemeSupported(CLEARKEY_UUID) }.getOrDefault(false)) {
                add(PluginDrmScheme.CLEARKEY.wireKey)
            }
        }
    }
}
