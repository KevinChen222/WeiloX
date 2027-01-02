package com.amplayer.navidrome.backup

import android.content.Context
import android.net.Uri
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.data.ArtistPageStyle
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.data.PluginHomeSectionOrderCodec
import com.amplayer.navidrome.data.TrackSwipeAction
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

/**
 * JSON envelope serializer, bounded SAF stream codec, and stable wire-token codecs for
 * [AmPlayerBackupPayload] v1–v6 archives.
 */
internal object BackupArchiveCodec {
    private const val LEGACY_SCHEMA_VERSION = AmPlayerBackupPayload.LEGACY_V1_SCHEMA_VERSION

    private val preferenceKeys = setOf(
        "themeModeName",
        "glassTierName",
        "wifiProfileKey",
        "cellularProfileKey",
        "streamingQualityCeilingKey",
        "replayGainModeName",
        "replayGainPreAmpDb",
        "crossfadeDurationSec",
        "crossfadeModeName",
        "playPauseFadeEnabled",
        "playPauseFadeDurationMs",
        "lyricsShowTranslation",
        "lyricsShowRomanization",
        "lyricsEnableLrcLib",
        "lyricsEnableAmllTtmlDb",
        "otherCacheLimitMb",
        "cacheRefreshPresetName",
        "imageCacheLimitMb",
        "swipeRightAction",
        "swipeLeftAction",
        "homeSectionOrder",
        "hiddenHomeSections",
        "pluginHomeSectionOrders",
        "cloudQueueSyncEnabled",
        "cloudQueueAutoResumeEnabled",
        "predictiveBackEnabled",
        "pinnedBottomBarTabs",
        "includePrereleaseUpdates",
        "artistPageStyle",
        "animatedArtworkEnabled",
        "animatedArtworkWifiOnly",
        "animatedArtworkExternalEnabled",
        "scrobbleHistorySyncEnabled",
        "disabledScrobbleServerIds",
        "parametricEq",
    )

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(payload: AmPlayerBackupPayload): String =
        json.encodeToString(payload)

    fun decode(rawJson: String): Result<AmPlayerBackupPayload> = runCatching {
        val document = parseDocument { json.parseToJsonElement(rawJson) } as? JsonObject
            ?: throw IllegalArgumentException("Backup must be a JSON object")
        val versionField = document["schemaVersion"]
        val version = if (versionField == null) {
            require("exportedAtEpochMs" in document) { "Unrecognized legacy backup" }
            LEGACY_SCHEMA_VERSION
        } else {
            require(versionField is JsonPrimitive && !versionField.isString) { "Invalid backup schemaVersion" }
            requireNotNull(versionField.intOrNull) { "Invalid backup schemaVersion" }
        }
        requireSupportedVersion(version)
        val hasExplicitSections = "includedSections" in document
        require(document.keys.any { it in preferenceKeys } || hasExplicitSections) {
            "Backup is missing WeiloX settings"
        }
        if (version > LEGACY_SCHEMA_VERSION && !hasExplicitSections) {
            require("servers" in document) { "Backup is missing its server list" }
        }
        val payload = parseDocument { json.decodeFromJsonElement<AmPlayerBackupPayload>(document) }
            .copy(schemaVersion = version)
        BackupSectionMigrators.prepareRestorePlan(payload)
        payload
    }

    fun requireSupportedVersion(version: Int) {
        require(version in LEGACY_SCHEMA_VERSION..AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION) {
            "Unsupported backup schemaVersion: $version"
        }
    }

    fun writeToUri(context: Context, uri: Uri, payload: AmPlayerBackupPayload): Result<Unit> =
        runCatching {
            val encoded = encode(payload).toByteArray(Charsets.UTF_8)
            require(encoded.size <= BackupManager.MAX_BACKUP_BYTES) { "Backup exceeds the file size limit" }
            context.contentResolver.openOutputStream(uri, "wt")?.use { stream ->
                stream.write(encoded)
            } ?: error("Unable to open backup output stream")
        }

    fun readFromUri(context: Context, uri: Uri): Result<AmPlayerBackupPayload> = runCatching {
        val stream = context.contentResolver.openInputStream(uri) ?: error("Unable to open backup input stream")
        readFromStream(stream).getOrThrow()
    }

    fun readFromStream(stream: InputStream): Result<AmPlayerBackupPayload> = runCatching {
        val content = stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer, 0, minOf(buffer.size, BackupManager.MAX_BACKUP_BYTES - output.size() + 1))
                if (read == -1) break
                require(output.size() + read <= BackupManager.MAX_BACKUP_BYTES) { "Backup exceeds the file size limit" }
                output.write(buffer, 0, read)
            }
            output.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }
        decode(content).getOrThrow()
    }

    private inline fun <T> parseDocument(block: () -> T): T = try {
        block()
    } catch (_: IllegalArgumentException) {
        // Serialization diagnostics can include parts of the document, including credentials.
        throw IllegalArgumentException("Invalid backup JSON")
    }
}

internal fun encodeBackupOutputBackendPreference(pref: AudioOutputBackendPreference): String = pref.name

internal fun decodeBackupOutputBackendPreference(raw: String): AudioOutputBackendPreference =
    requireNotNull(AudioOutputBackendPreference.entries.find { it.name == raw }) {
        "Unsupported backup outputBackendPreferenceName"
    }

internal fun encodeBackupBufferProfile(profile: AudioBufferProfile): String = profile.name

internal fun decodeBackupBufferProfile(raw: String): AudioBufferProfile =
    requireNotNull(AudioBufferProfile.entries.find { it.name == raw }) {
        "Unsupported backup bufferProfileName"
    }

internal fun encodeBackupDsdOutputMode(mode: DsdOutputMode): String = mode.name

internal fun decodeBackupDsdOutputMode(raw: String): DsdOutputMode =
    requireNotNull(DsdOutputMode.fromWireOrLegacy(raw)) {
        "Unsupported backup dsdOutputModeName"
    }

internal fun encodeBackupCrossfadeMode(mode: CrossfadeMode): String = mode.wireKey

internal fun decodeBackupCrossfadeMode(raw: String): CrossfadeMode =
    requireNotNull(CrossfadeMode.fromWireKey(raw)) {
        "Unsupported backup crossfadeModeName"
    }

/** Stable published wire codec for [ReplayGainMode] decoupled from Kotlin enum constant names. */
internal fun encodeBackupReplayGainMode(mode: ReplayGainMode): String = when (mode) {
    ReplayGainMode.OFF -> "OFF"
    ReplayGainMode.TRACK -> "TRACK"
    ReplayGainMode.ALBUM -> "ALBUM"
    ReplayGainMode.AUTO -> "AUTO"
}

internal fun decodeBackupReplayGainMode(raw: String): ReplayGainMode = when (raw) {
    "OFF" -> ReplayGainMode.OFF
    "TRACK" -> ReplayGainMode.TRACK
    "ALBUM" -> ReplayGainMode.ALBUM
    "AUTO" -> ReplayGainMode.AUTO
    else -> throw IllegalArgumentException("Unsupported backup replayGainModeName")
}

/** Stable published wire codec for [AmThemeMode] decoupled from Kotlin enum constant names. */
internal fun encodeBackupThemeMode(mode: AmThemeMode): String = when (mode) {
    AmThemeMode.SYSTEM -> "SYSTEM"
    AmThemeMode.LIGHT -> "LIGHT"
    AmThemeMode.DARK -> "DARK"
    AmThemeMode.OLED_BLACK -> "OLED_BLACK"
}

internal fun decodeBackupThemeMode(raw: String): AmThemeMode = when (raw) {
    "SYSTEM" -> AmThemeMode.SYSTEM
    "LIGHT" -> AmThemeMode.LIGHT
    "DARK" -> AmThemeMode.DARK
    "OLED_BLACK" -> AmThemeMode.OLED_BLACK
    else -> throw IllegalArgumentException("Unsupported backup themeModeName")
}

internal fun encodeBackupCacheRefreshPreset(preset: CacheRefreshPreset): String = when (preset) {
    CacheRefreshPreset.FAST -> "FAST"
    CacheRefreshPreset.STANDARD -> "STANDARD"
    CacheRefreshPreset.DATA_SAVER -> "DATA_SAVER"
}

internal fun decodeBackupCacheRefreshPreset(raw: String): CacheRefreshPreset = when (raw) {
    "FAST" -> CacheRefreshPreset.FAST
    "STANDARD" -> CacheRefreshPreset.STANDARD
    "DATA_SAVER" -> CacheRefreshPreset.DATA_SAVER
    else -> throw IllegalArgumentException("Unsupported backup cacheRefreshPresetName")
}

internal fun encodeBackupTrackSwipeAction(action: TrackSwipeAction): String = action.wireKey

internal fun decodeBackupTrackSwipeAction(raw: String, fieldName: String): TrackSwipeAction =
    requireNotNull(TrackSwipeAction.fromWireKeyOrNull(raw)) {
        "Unsupported backup $fieldName"
    }

internal fun encodeBackupArtistPageStyle(style: ArtistPageStyle): String = style.wireKey

internal fun decodeBackupArtistPageStyle(raw: String): ArtistPageStyle =
    requireNotNull(ArtistPageStyle.fromWireKeyOrNull(raw)) {
        "Unsupported backup artistPageStyle"
    }

internal fun encodeBackupHomeSectionKeys(keys: Collection<HomeSectionKey>): List<String> =
    keys.map { it.wireKey }

internal fun decodeBackupHomeSectionOrder(rawKeys: List<String>): List<HomeSectionKey> =
    HomeSectionKey.normalizeOrderFromRaw(rawKeys)

internal fun decodeBackupHiddenHomeSections(rawKeys: List<String>): Set<HomeSectionKey> =
    HomeSectionKey.parseHiddenFromRaw(rawKeys)

internal fun encodeBackupPluginHomeSectionOrders(
    orders: Map<String, List<String>>,
): Map<String, List<String>> = PluginHomeSectionOrderCodec.sanitizeMap(orders)
    .mapValuesTo(LinkedHashMap()) { (_, value) -> value.toList() }

internal fun decodeBackupPluginHomeSectionOrders(
    rawOrders: Map<String, List<String>>,
): Map<String, List<String>> = PluginHomeSectionOrderCodec.sanitizeMap(rawOrders)
    .mapValuesTo(LinkedHashMap()) { (_, value) -> value.toList() }

internal fun encodeBackupPinnedBottomBarTabs(tabs: Collection<AmTabDestination>): List<String> =
    AmTabDestination.sanitizeExtraPinnedTabs(tabs).map { it.wireKey }

internal fun decodeBackupPinnedBottomBarTabs(rawKeys: List<String>): List<AmTabDestination> =
    AmTabDestination.parseExtraPinnedTabsFromRaw(rawKeys)

internal fun encodeBackupRouteMode(mode: EndpointRouteMode): String = when (mode) {
    EndpointRouteMode.AUTO -> "AUTO"
    EndpointRouteMode.PREFER_PINNED -> "PREFER_PINNED"
    EndpointRouteMode.LOCK_PINNED -> "LOCK_PINNED"
}

internal fun decodeBackupRouteMode(raw: String): EndpointRouteMode = when (raw) {
    "AUTO" -> EndpointRouteMode.AUTO
    "PREFER_PINNED" -> EndpointRouteMode.PREFER_PINNED
    "LOCK_PINNED" -> EndpointRouteMode.LOCK_PINNED
    else -> throw IllegalArgumentException("Unsupported backup routeModeName")
}

internal fun encodeBackupEndpointTlsMode(mode: EndpointTlsMode): String = when (mode) {
    EndpointTlsMode.SYSTEM_DEFAULT -> "SYSTEM_DEFAULT"
    EndpointTlsMode.PINNED_SHA256 -> "PINNED_SHA256"
}

internal fun decodeBackupEndpointTlsMode(raw: String): EndpointTlsMode = when (raw) {
    "SYSTEM_DEFAULT" -> EndpointTlsMode.SYSTEM_DEFAULT
    "PINNED_SHA256" -> EndpointTlsMode.PINNED_SHA256
    else -> throw IllegalArgumentException("Unsupported backup endpoint tlsModeName")
}

internal fun encodeBackupEndpointNetworkScope(scope: EndpointNetworkScope): String = when (scope) {
    EndpointNetworkScope.ANY -> "ANY"
    EndpointNetworkScope.WIFI_OR_LAN -> "WIFI_OR_LAN"
    EndpointNetworkScope.CELLULAR -> "CELLULAR"
    EndpointNetworkScope.VPN -> "VPN"
}

internal fun decodeBackupEndpointNetworkScope(raw: String): EndpointNetworkScope = when (raw) {
    "ANY" -> EndpointNetworkScope.ANY
    "WIFI_OR_LAN" -> EndpointNetworkScope.WIFI_OR_LAN
    "CELLULAR" -> EndpointNetworkScope.CELLULAR
    "VPN" -> EndpointNetworkScope.VPN
    else -> throw IllegalArgumentException("Unsupported backup endpoint networkScopeName")
}

internal fun parseBackupTranscodeProfile(key: String): TranscodeProfile {
    val separatorIdx = key.indexOf(':')
    require(separatorIdx > 0 && separatorIdx == key.lastIndexOf(':')) {
        "Invalid backup transcode profile key"
    }
    val formatToken = key.substring(0, separatorIdx)
    val bitrateToken = key.substring(separatorIdx + 1)
    val format = AudioFormat.entries.firstOrNull {
        it.apiFormatParam == formatToken && it != AudioFormat.UNKNOWN
    } ?: throw IllegalArgumentException("Unsupported backup audio format")
    val bitrate = bitrateToken.toIntOrNull()
        ?: throw IllegalArgumentException("Invalid backup bitrate")
    return TranscodeProfile(format, bitrate)
}

private const val BACKUP_PEQ_MIN_FREQ_HZ = 20.0
private const val BACKUP_PEQ_MAX_FREQ_HZ = 20_000.0
private const val BACKUP_PEQ_MIN_GAIN_DB = -24.0
private const val BACKUP_PEQ_MAX_GAIN_DB = 24.0
private const val BACKUP_PEQ_MIN_Q = 0.1
private const val BACKUP_PEQ_MAX_Q = 16.0

internal fun encodeBackupParametricEq(settings: ParametricEqSettings): BackupParametricEq =
    BackupParametricEq(
        enabled = settings.enabled,
        preampDb = if (settings.preampDb.isFinite()) {
            settings.preampDb.coerceIn(BACKUP_PEQ_MIN_GAIN_DB, BACKUP_PEQ_MAX_GAIN_DB)
        } else {
            0.0
        },
        bands = settings.bands
            .take(ParametricEqSettings.MAX_BANDS)
            .map { band ->
                BackupPeqBand(
                    typeName = band.type.name,
                    frequencyHz = band.frequencyHz.coerceIn(BACKUP_PEQ_MIN_FREQ_HZ, BACKUP_PEQ_MAX_FREQ_HZ),
                    q = band.q.coerceIn(BACKUP_PEQ_MIN_Q, BACKUP_PEQ_MAX_Q),
                    gainDb = band.gainDb.coerceIn(BACKUP_PEQ_MIN_GAIN_DB, BACKUP_PEQ_MAX_GAIN_DB),
                )
            },
    )

internal fun decodeBackupParametricEq(raw: BackupParametricEq): ParametricEqSettings {
    val sanitizedPreampDb = if (raw.preampDb.isFinite()) {
        raw.preampDb.coerceIn(BACKUP_PEQ_MIN_GAIN_DB, BACKUP_PEQ_MAX_GAIN_DB)
    } else {
        0.0
    }
    val sanitizedBands = raw.bands
        .asSequence()
        .mapNotNull { band ->
            val trimmedType = band.typeName.trim()
            val filterType = PeqFilterType.entries.firstOrNull { it.name == trimmedType }
                ?: return@mapNotNull null
            if (!band.frequencyHz.isFinite() || !band.q.isFinite() || !band.gainDb.isFinite()) {
                return@mapNotNull null
            }
            PeqBand(
                type = filterType,
                frequencyHz = band.frequencyHz.coerceIn(BACKUP_PEQ_MIN_FREQ_HZ, BACKUP_PEQ_MAX_FREQ_HZ),
                q = band.q.coerceIn(BACKUP_PEQ_MIN_Q, BACKUP_PEQ_MAX_Q),
                gainDb = band.gainDb.coerceIn(BACKUP_PEQ_MIN_GAIN_DB, BACKUP_PEQ_MAX_GAIN_DB),
            )
        }
        .take(ParametricEqSettings.MAX_BANDS)
        .toList()
    return ParametricEqSettings(
        enabled = raw.enabled,
        preampDb = sanitizedPreampDb,
        bands = sanitizedBands,
    )
}
