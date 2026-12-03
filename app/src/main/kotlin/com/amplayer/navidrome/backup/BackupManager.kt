package com.amplayer.navidrome.backup

import android.content.Context
import android.net.Uri
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.subsonic.ServerBackupEntry
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.normalizeAndValidateServerBackup
import com.amplayer.navidrome.core.subsonic.validateServerBackup
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

/** Versioned SAF backup. Version 2 files include portable plaintext server credentials. */
@Serializable
data class AmPlayerBackupPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long = 0L,
    val themeModeName: String = "SYSTEM",
    val glassTierName: String = "BALANCED_HAZE",
    val wifiProfileKey: String = "raw:0",
    val cellularProfileKey: String = "opus:160",
    val replayGainModeName: String = "AUTO",
    val replayGainPreAmpDb: Double = 0.0,
    val crossfadeDurationSec: Int = 0,
    val lyricsShowTranslation: Boolean = true,
    val lyricsShowRomanization: Boolean = false,
    val lyricsEnableLrcLib: Boolean = false,
    val lyricsEnableAmllTtmlDb: Boolean = false,
    val servers: List<BackupServerProfile> = emptyList(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

@Serializable
data class BackupServerProfile(
    val name: String,
    val primaryUrl: String,
    val fallbackUrl: String? = null,
    val fallbackUrls: List<String> = emptyList(),
    val username: String,
    val authModeName: String,
    val allowInsecureHttp: Boolean = false,
    val id: String? = null,
    val kindName: String = ServerKind.SUBSONIC.name,
    val isActive: Boolean = false,
    val pinnedCertSha256: String? = null,
    val musicFolderId: String? = null,
    val capabilities: BackupServerCapabilities = BackupServerCapabilities(),
    val credential: String? = null,
) {
    override fun toString(): String = "BackupServerProfile(id=$id, credential=<redacted>)"
}

@Serializable
data class BackupServerCapabilities(
    val isOpenSubsonic: Boolean = false,
    val serverType: String? = null,
    val serverVersion: String? = null,
    val apiVersion: String = OpenSubsonicCapabilities.DEFAULT_SUBSONIC_API_VERSION,
    val formPostVersion: Int? = null,
    val transcodeOffsetVersion: Int? = null,
    val songLyricsVersion: Int? = null,
    val apiKeyAuthenticationVersion: Int? = null,
    val supportedExtensions: Map<String, List<Int>> = emptyMap(),
)

object BackupManager {
    private const val LEGACY_SCHEMA_VERSION = 1
    internal const val MAX_BACKUP_BYTES = 2 * 1024 * 1024
    private val preferenceKeys = setOf(
        "themeModeName", "glassTierName", "wifiProfileKey", "cellularProfileKey",
        "replayGainModeName", "replayGainPreAmpDb", "crossfadeDurationSec",
        "lyricsShowTranslation", "lyricsShowRomanization", "lyricsEnableLrcLib", "lyricsEnableAmllTtmlDb",
    )
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(payload: AmPlayerBackupPayload): String = json.encodeToString(payload)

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
        require(document.keys.any { it in preferenceKeys }) { "Backup is missing WeiloX settings" }
        if (version > LEGACY_SCHEMA_VERSION) {
            require("servers" in document) { "Backup is missing its server list" }
        }
        val payload = parseDocument { json.decodeFromJsonElement<AmPlayerBackupPayload>(document) }
            .copy(schemaVersion = version)
        prepareRestorePlan(payload)
        payload
    }

    private inline fun <T> parseDocument(block: () -> T): T = try {
        block()
    } catch (_: IllegalArgumentException) {
        // Serialization diagnostics can include parts of the document, including credentials.
        throw IllegalArgumentException("Invalid backup JSON")
    }

    suspend fun withServers(
        payload: AmPlayerBackupPayload,
        repository: ServerRepository,
    ): AmPlayerBackupPayload = payload.copy(
        schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
        servers = repository.exportBackupServers().also(::validateServerBackup).map { it.toProfile() },
    )

    internal fun validateServers(payload: AmPlayerBackupPayload) {
        validatedEntries(payload)
    }

    internal fun prepareRestorePlan(payload: AmPlayerBackupPayload): ValidatedBackupRestorePlan {
        requireSupportedVersion(payload.schemaVersion)
        val themeMode = decodeBackupThemeMode(payload.themeModeName)
        val wifiProfile = parseBackupTranscodeProfile(payload.wifiProfileKey)
        val cellularProfile = parseBackupTranscodeProfile(payload.cellularProfileKey)
        val replayGainMode = decodeBackupReplayGainMode(payload.replayGainModeName)
        require(
            payload.replayGainPreAmpDb.isFinite() &&
                payload.replayGainPreAmpDb in PlaybackSettings.MIN_PRE_AMP_DB..PlaybackSettings.MAX_PRE_AMP_DB,
        ) {
            "Backup replayGainPreAmpDb is out of range"
        }
        require(
            payload.crossfadeDurationSec in
                PlaybackSettings.MIN_CROSSFADE_DURATION_SEC..PlaybackSettings.MAX_CROSSFADE_DURATION_SEC,
        ) {
            "Backup crossfadeDurationSec is out of range"
        }
        val serverEntries = validatedEntries(payload)
        return ValidatedBackupRestorePlan(
            schemaVersion = payload.schemaVersion,
            themeMode = themeMode,
            glassTierName = payload.glassTierName,
            wifiProfile = wifiProfile,
            cellularProfile = cellularProfile,
            replayGainMode = replayGainMode,
            replayGainPreAmpDb = payload.replayGainPreAmpDb,
            crossfadeDurationSec = payload.crossfadeDurationSec,
            lyricsShowTranslation = payload.lyricsShowTranslation,
            lyricsShowRomanization = payload.lyricsShowRomanization,
            lyricsEnableLrcLib = payload.lyricsEnableLrcLib,
            lyricsEnableAmllTtmlDb = payload.lyricsEnableAmllTtmlDb,
            serverEntries = serverEntries,
        )
    }

    suspend fun restoreServers(payload: AmPlayerBackupPayload, repository: ServerRepository) {
        val entries = validatedEntries(payload)
        restoreValidatedServers(entries, repository)
    }

    internal suspend fun restoreValidatedServers(
        entries: List<ServerBackupEntry>,
        repository: ServerRepository,
    ) {
        if (entries.isNotEmpty()) repository.restoreBackupServers(entries)
    }

    private fun validatedEntries(payload: AmPlayerBackupPayload): List<ServerBackupEntry> {
        requireSupportedVersion(payload.schemaVersion)
        // Version 1 listed servers for reference and did not preserve IDs or credentials.
        if (payload.schemaVersion == LEGACY_SCHEMA_VERSION) return emptyList()
        return normalizeAndValidateServerBackup(payload.servers.map { it.toEntry() })
    }

    private fun requireSupportedVersion(version: Int) {
        require(version in LEGACY_SCHEMA_VERSION..AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION) {
            "Unsupported backup schemaVersion: $version"
        }
    }

    fun writeToUri(context: Context, uri: Uri, payload: AmPlayerBackupPayload): Result<Unit> =
        runCatching {
            val encoded = encode(payload).toByteArray(Charsets.UTF_8)
            require(encoded.size <= MAX_BACKUP_BYTES) { "Backup exceeds the file size limit" }
            context.contentResolver.openOutputStream(uri, "wt")?.use { stream ->
                stream.write(encoded)
            } ?: error("Unable to open backup output stream")
        }

    fun readFromUri(context: Context, uri: Uri): Result<AmPlayerBackupPayload> = runCatching {
        val stream = context.contentResolver.openInputStream(uri) ?: error("Unable to open backup input stream")
        readFromStream(stream).getOrThrow()
    }

    internal fun readFromStream(stream: InputStream): Result<AmPlayerBackupPayload> = runCatching {
        val content = stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer, 0, minOf(buffer.size, MAX_BACKUP_BYTES - output.size() + 1))
                if (read == -1) break
                require(output.size() + read <= MAX_BACKUP_BYTES) { "Backup exceeds the file size limit" }
                output.write(buffer, 0, read)
            }
            output.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }
        decode(content).getOrThrow()
    }
}

private fun ServerBackupEntry.toProfile(): BackupServerProfile {
    val resolvedFallbacks = config.fallbackUrls.ifEmpty { listOfNotNull(config.fallbackUrl) }
    return BackupServerProfile(
        name = config.name,
        primaryUrl = config.primaryUrl,
        fallbackUrl = resolvedFallbacks.firstOrNull(),
        fallbackUrls = resolvedFallbacks,
        username = config.username,
        authModeName = config.authMode.name,
        allowInsecureHttp = config.allowInsecureHttp,
        id = config.id.value,
        kindName = config.kind.name,
        isActive = config.isActive,
        pinnedCertSha256 = config.pinnedCertSha256,
        musicFolderId = config.musicFolderId,
        capabilities = config.capabilities.run {
            BackupServerCapabilities(
                isOpenSubsonic = isOpenSubsonic,
                serverType = serverType,
                serverVersion = serverVersion,
                apiVersion = apiVersion,
                formPostVersion = formPostVersion,
                transcodeOffsetVersion = transcodeOffsetVersion,
                songLyricsVersion = songLyricsVersion,
                apiKeyAuthenticationVersion = apiKeyAuthenticationVersion,
                supportedExtensions = supportedExtensions.mapValues { it.value.toList() },
            )
        },
        credential = credential,
    )
}

private fun BackupServerProfile.toEntry(): ServerBackupEntry {
    val resolvedFallbacks = fallbackUrls.ifEmpty { listOfNotNull(fallbackUrl) }.toImmutableList()
    return ServerBackupEntry(
        config = ServerConfig(
            id = ServerId(requireNotNull(id) { "Backup is missing a server ID" }),
            name = name,
            primaryUrl = primaryUrl,
            fallbackUrl = resolvedFallbacks.firstOrNull(),
            fallbackUrls = resolvedFallbacks,
            username = username,
            authMode = requireNotNull(AuthMode.entries.find { it.name == authModeName }) {
                "Unsupported backup server authentication mode"
            },
            kind = requireNotNull(ServerKind.entries.find { it.name == kindName }) {
                "Unsupported backup server type"
            },
            isActive = isActive,
            allowInsecureHttp = allowInsecureHttp,
            pinnedCertSha256 = pinnedCertSha256,
            musicFolderId = musicFolderId,
            capabilities = capabilities.run {
                OpenSubsonicCapabilities(
                    isOpenSubsonic = isOpenSubsonic,
                    serverType = serverType,
                    serverVersion = serverVersion,
                    apiVersion = apiVersion,
                    formPostVersion = formPostVersion,
                    transcodeOffsetVersion = transcodeOffsetVersion,
                    songLyricsVersion = songLyricsVersion,
                    apiKeyAuthenticationVersion = apiKeyAuthenticationVersion,
                    supportedExtensions = supportedExtensions.mapValues { it.value.toImmutableList() }.toImmutableMap(),
                )
            },
        ),
        credential = credential,
    )
}

internal data class ValidatedBackupRestorePlan(
    val schemaVersion: Int,
    val themeMode: AmThemeMode,
    val glassTierName: String,
    val wifiProfile: TranscodeProfile,
    val cellularProfile: TranscodeProfile,
    val replayGainMode: ReplayGainMode,
    val replayGainPreAmpDb: Double,
    val crossfadeDurationSec: Int,
    val lyricsShowTranslation: Boolean,
    val lyricsShowRomanization: Boolean,
    val lyricsEnableLrcLib: Boolean,
    val lyricsEnableAmllTtmlDb: Boolean,
    val serverEntries: List<ServerBackupEntry>,
) {
    override fun toString(): String =
        "ValidatedBackupRestorePlan(schemaVersion=$schemaVersion, serverCount=${serverEntries.size})"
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
