package com.amplayer.navidrome.backup

import android.content.Context
import android.net.Uri
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.subsonic.DuplicateServerUrlsException
import com.amplayer.navidrome.core.subsonic.ServerBackupEntry
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer
import com.amplayer.navidrome.core.subsonic.normalizeAndValidateServerBackup
import com.amplayer.navidrome.core.subsonic.tls.CertificateFingerprint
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

/**
 * Versioned SAF backup.
 * - v1: Preferences only (server list is reference-only without credentials).
 * - v2: Portable plaintext server credentials with ordered fallback URLs and server-wide TLS/HTTP.
 * - v3: Multi-endpoint per-route metadata (labels, order, network scope, per-route HTTP & TOFU TLS),
 *   route selection mode (`routeMode`, `preferredEndpointId`), plus Other Cache quota & refresh preset.
 */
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
    val otherCacheLimitMb: Int? = null,
    val cacheRefreshPresetName: String? = null,
    val imageCacheLimitMb: Int? = null,
    val servers: List<BackupServerProfile> = emptyList(),
    val directBypass: Boolean? = null,
) {
    companion object {
        const val LEGACY_V1_SCHEMA_VERSION = 1
        const val V2_SCHEMA_VERSION = 2
        const val CURRENT_SCHEMA_VERSION = 3
    }
}

@Serializable
data class BackupServerEndpoint(
    val id: String,
    val label: String = "",
    val url: String,
    val enabled: Boolean = true,
    val allowInsecureHttp: Boolean = false,
    val tlsModeName: String = EndpointTlsMode.SYSTEM_DEFAULT.name,
    val pinnedCertSha256: String? = null,
    val networkScopeName: String = EndpointNetworkScope.ANY.name,
)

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
    val endpoints: List<BackupServerEndpoint> = emptyList(),
    val routeModeName: String = EndpointRouteMode.AUTO.name,
    val preferredEndpointId: String? = null,
    val backgroundCatalogSyncEnabled: Boolean = true,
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

enum class V2DowngradeIssueKind {
    MIXED_HTTP_POLICY,
    MULTIPLE_DISTINCT_PINS,
    MIXED_TLS_MODES,
}

data class V2ServerDowngradeIssue(
    val serverName: String,
    val reasons: List<V2DowngradeIssueKind>,
)

sealed interface V2ExportAssessment {
    data class Lossless(val payload: AmPlayerBackupPayload) : V2ExportAssessment

    data class RequiresDecision(
        val v3Payload: AmPlayerBackupPayload,
        val primaryOnlyV2Payload: AmPlayerBackupPayload,
        val issues: List<V2ServerDowngradeIssue>,
    ) : V2ExportAssessment
}

object BackupManager {
    private const val LEGACY_SCHEMA_VERSION = AmPlayerBackupPayload.LEGACY_V1_SCHEMA_VERSION
    internal const val MAX_BACKUP_BYTES = 2 * 1024 * 1024
    private val sha256HexRegex = Regex("[0-9A-F]{64}")
    private val preferenceKeys = setOf(
        "themeModeName", "glassTierName", "wifiProfileKey", "cellularProfileKey",
        "replayGainModeName", "replayGainPreAmpDb", "crossfadeDurationSec",
        "lyricsShowTranslation", "lyricsShowRomanization", "lyricsEnableLrcLib", "lyricsEnableAmllTtmlDb",
        "otherCacheLimitMb", "cacheRefreshPresetName", "imageCacheLimitMb",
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

    /**
     * Evaluates whether a v3 backup snapshot can be losslessly reduced to v2's single-pin and
     * single-HTTP-policy server format. When every remote server is safely representable in v2,
     * returns [V2ExportAssessment.Lossless]; otherwise returns [V2ExportAssessment.RequiresDecision]
     * with both the full v3 payload and a compatible primary-route-only v2 fallback.
     */
    fun assessV2Export(v3Payload: AmPlayerBackupPayload): V2ExportAssessment {
        val issues = mutableListOf<V2ServerDowngradeIssue>()
        val losslessServers = mutableListOf<BackupServerProfile>()
        val primaryOnlyServers = mutableListOf<BackupServerProfile>()

        for (profile in v3Payload.servers) {
            if (profile.kindName == ServerKind.LOCAL_FOLDER.name) {
                val localV2 = profile.copy(
                    endpoints = emptyList(),
                    routeModeName = EndpointRouteMode.AUTO.name,
                    preferredEndpointId = null,
                )
                losslessServers += localV2
                primaryOnlyServers += localV2
                continue
            }

            val resolved = profile.effectiveBackupEndpoints()
            val enabledEndpoints = resolved.filter { it.enabled }.ifEmpty { resolved }
            val reasons = detectV2Incompatibilities(enabledEndpoints)
            if (reasons.isEmpty()) {
                val converted = profile.toV2CompatibleProfile(enabledEndpoints)
                losslessServers += converted
                primaryOnlyServers += converted
            } else {
                issues += V2ServerDowngradeIssue(serverName = profile.name, reasons = reasons)
                val primaryEndpoint = enabledEndpoints.firstOrNull { it.id == profile.preferredEndpointId }
                    ?: enabledEndpoints.first()
                primaryOnlyServers += profile.toV2CompatibleProfile(listOf(primaryEndpoint))
            }
        }

        val baseV2 = v3Payload.copy(
            schemaVersion = AmPlayerBackupPayload.V2_SCHEMA_VERSION,
            otherCacheLimitMb = null,
            cacheRefreshPresetName = null,
            imageCacheLimitMb = null,
        )
        return if (issues.isEmpty()) {
            V2ExportAssessment.Lossless(baseV2.copy(servers = losslessServers))
        } else {
            V2ExportAssessment.RequiresDecision(
                v3Payload = v3Payload.copy(schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION),
                primaryOnlyV2Payload = baseV2.copy(servers = primaryOnlyServers),
                issues = issues,
            )
        }
    }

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
        val otherCacheLimitMb = (payload.otherCacheLimitMb ?: payload.imageCacheLimitMb)?.also { limit ->
            require(limit in OtherCacheQuotaAllocation.MIN_LIMIT_MB..OtherCacheQuotaAllocation.MAX_LIMIT_MB) {
                "Backup otherCacheLimitMb is out of range"
            }
        }
        val cacheRefreshPreset = payload.cacheRefreshPresetName?.let(::decodeBackupCacheRefreshPreset)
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
            directBypass = payload.directBypass,
            lyricsShowTranslation = payload.lyricsShowTranslation,
            lyricsShowRomanization = payload.lyricsShowRomanization,
            lyricsEnableLrcLib = payload.lyricsEnableLrcLib,
            lyricsEnableAmllTtmlDb = payload.lyricsEnableAmllTtmlDb,
            otherCacheLimitMb = otherCacheLimitMb,
            cacheRefreshPreset = cacheRefreshPreset,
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
        return normalizeAndValidateServerBackup(
            payload.servers.map { it.toEntry(schemaVersion = payload.schemaVersion) },
        )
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

    private fun detectV2Incompatibilities(endpoints: List<BackupServerEndpoint>): List<V2DowngradeIssueKind> {
        if (endpoints.size <= 1) return emptyList()
        val reasons = mutableListOf<V2DowngradeIssueKind>()

        val httpPolicies = endpoints.map { it.allowInsecureHttp }.distinct()
        if (httpPolicies.size > 1) {
            reasons += V2DowngradeIssueKind.MIXED_HTTP_POLICY
        }

        val httpsEndpoints = endpoints.filter { it.url.trim().startsWith("https://", ignoreCase = true) }
        if (httpsEndpoints.size > 1) {
            val pins = httpsEndpoints.mapNotNull { ep ->
                if (ep.tlsModeName == EndpointTlsMode.PINNED_SHA256.name && !ep.pinnedCertSha256.isNullOrBlank()) {
                    CertificateFingerprint.normalize(ep.pinnedCertSha256)
                } else {
                    null
                }
            }
            val distinctPins = pins.distinct()
            if (distinctPins.size > 1) {
                reasons += V2DowngradeIssueKind.MULTIPLE_DISTINCT_PINS
            }
            val pinnedCount = pins.size
            if (pinnedCount in 1 until httpsEndpoints.size) {
                reasons += V2DowngradeIssueKind.MIXED_TLS_MODES
            }
        }
        return reasons
    }

    internal fun normalizeBackupPin(rawPin: String): String {
        val normalized = CertificateFingerprint.normalize(rawPin)
        require(sha256HexRegex.matches(normalized)) { "Invalid certificate fingerprint in backup" }
        return CertificateFingerprint.formatColonHex(normalized)
    }
}

private fun ServerBackupEntry.toProfile(): BackupServerProfile {
    val isLocal = config.isLocalFolder
    val resolvedEndpoints = if (isLocal) emptyList() else config.resolvedEndpoints()
    val primaryUrl = if (isLocal) {
        config.primaryUrl
    } else {
        resolvedEndpoints.firstOrNull()?.url ?: config.primaryUrl
    }
    val resolvedFallbacks = if (isLocal) {
        emptyList()
    } else if (resolvedEndpoints.isNotEmpty()) {
        resolvedEndpoints.drop(1).map { it.url }
    } else {
        config.fallbackUrls.ifEmpty { listOfNotNull(config.fallbackUrl) }
    }
    val backupEndpoints = resolvedEndpoints.map { ep ->
        BackupServerEndpoint(
            id = ep.id,
            label = ep.label,
            url = ep.url,
            enabled = ep.enabled,
            allowInsecureHttp = ep.allowInsecureHttp,
            tlsModeName = encodeBackupEndpointTlsMode(ep.tlsMode),
            pinnedCertSha256 = ep.pinnedCertSha256,
            networkScopeName = encodeBackupEndpointNetworkScope(ep.networkScope),
        )
    }
    val compatAllowHttp = if (isLocal) false else resolvedEndpoints.any { it.allowInsecureHttp } || config.allowInsecureHttp
    val compatPin = if (isLocal) {
        null
    } else {
        deriveCompatTopLevelPin(resolvedEndpoints) ?: config.pinnedCertSha256.takeIf { resolvedEndpoints.isEmpty() }
    }
    return BackupServerProfile(
        name = config.name,
        primaryUrl = primaryUrl,
        fallbackUrl = resolvedFallbacks.firstOrNull(),
        fallbackUrls = resolvedFallbacks,
        username = config.username,
        authModeName = config.authMode.name,
        allowInsecureHttp = compatAllowHttp,
        id = config.id.value,
        kindName = config.kind.name,
        isActive = config.isActive,
        pinnedCertSha256 = compatPin,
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
        endpoints = backupEndpoints,
        routeModeName = encodeBackupRouteMode(config.routeMode),
        preferredEndpointId = config.preferredEndpointId,
        backgroundCatalogSyncEnabled = config.backgroundCatalogSyncEnabled,
    )
}

private fun BackupServerProfile.effectiveBackupEndpoints(): List<BackupServerEndpoint> {
    if (endpoints.isNotEmpty()) return endpoints
    val fallbacks = fallbackUrls.ifEmpty { listOfNotNull(fallbackUrl) }
    val urls = listOf(primaryUrl) + fallbacks
    return urls.mapIndexed { idx, url ->
        val isHttps = url.trim().startsWith("https://", ignoreCase = true)
        val pin = pinnedCertSha256?.takeIf { isHttps && it.isNotBlank() }
        BackupServerEndpoint(
            id = if (idx == 0) "ep-primary" else "ep-fallback-$idx",
            label = "",
            url = url,
            enabled = true,
            allowInsecureHttp = allowInsecureHttp,
            tlsModeName = if (pin != null) EndpointTlsMode.PINNED_SHA256.name else EndpointTlsMode.SYSTEM_DEFAULT.name,
            pinnedCertSha256 = pin,
            networkScopeName = EndpointNetworkScope.ANY.name,
        )
    }
}

private fun BackupServerProfile.toV2CompatibleProfile(
    selectedEndpoints: List<BackupServerEndpoint>,
): BackupServerProfile {
    val primary = selectedEndpoints.first()
    val fallbacks = selectedEndpoints.drop(1).map { it.url }
    val allowHttp = selectedEndpoints.any { it.allowInsecureHttp }
    val pin = selectedEndpoints.firstOrNull {
        it.tlsModeName == EndpointTlsMode.PINNED_SHA256.name && !it.pinnedCertSha256.isNullOrBlank()
    }?.pinnedCertSha256
    return copy(
        primaryUrl = primary.url,
        fallbackUrl = fallbacks.firstOrNull(),
        fallbackUrls = fallbacks,
        allowInsecureHttp = allowHttp,
        pinnedCertSha256 = pin,
        endpoints = emptyList(),
        routeModeName = EndpointRouteMode.AUTO.name,
        preferredEndpointId = null,
    )
}

private fun BackupServerProfile.toEntry(schemaVersion: Int): ServerBackupEntry {
    val resolvedKind = requireNotNull(ServerKind.entries.find { it.name == kindName }) {
        "Unsupported backup server type"
    }
    val resolvedAuth = requireNotNull(AuthMode.entries.find { it.name == authModeName }) {
        "Unsupported backup server authentication mode"
    }
    val serverId = ServerId(requireNotNull(id) { "Backup is missing a server ID" })

    if (resolvedKind == ServerKind.LOCAL_FOLDER) {
        val resolvedFallbacks = fallbackUrls.ifEmpty { listOfNotNull(fallbackUrl) }.toImmutableList()
        return ServerBackupEntry(
            config = ServerConfig(
                id = serverId,
                name = name,
                primaryUrl = primaryUrl,
                fallbackUrl = resolvedFallbacks.firstOrNull(),
                fallbackUrls = resolvedFallbacks,
                username = username,
                authMode = resolvedAuth,
                kind = resolvedKind,
                isActive = isActive,
                allowInsecureHttp = allowInsecureHttp,
                pinnedCertSha256 = pinnedCertSha256,
                musicFolderId = musicFolderId,
                capabilities = capabilities.toDomain(),
                backgroundCatalogSyncEnabled = backgroundCatalogSyncEnabled,
            ),
            credential = credential,
        )
    }

    val routeMode = if (schemaVersion >= AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION) {
        decodeBackupRouteMode(routeModeName)
    } else {
        EndpointRouteMode.AUTO
    }

    if (endpoints.isNotEmpty()) {
        val seenIds = HashSet<String>(endpoints.size)
        val canonicalKeys = mutableListOf<String>()
        val normalizedEndpoints = endpoints.map { ep ->
            val cleanId = ep.id.trim()
            require(cleanId.isNotEmpty()) { "Backup endpoint ID must not be blank" }
            require(seenIds.add(cleanId)) { "Backup contains duplicate endpoint IDs" }
            val tlsMode = decodeBackupEndpointTlsMode(ep.tlsModeName)
            val networkScope = decodeBackupEndpointNetworkScope(ep.networkScopeName)
            val normalizedUrl = SubsonicUrlNormalizer.normalizeBaseUrl(
                rawUrl = ep.url,
                allowInsecureHttp = ep.allowInsecureHttp,
            )
            canonicalKeys += SubsonicUrlNormalizer.canonicalEndpointKey(
                rawUrl = normalizedUrl,
                allowInsecureHttp = ep.allowInsecureHttp,
            )
            val formattedPin = when (tlsMode) {
                EndpointTlsMode.PINNED_SHA256 -> {
                    require(normalizedUrl.startsWith("https://", ignoreCase = true)) {
                        "Certificate pinning requires an HTTPS endpoint URL"
                    }
                    val rawPin = requireNotNull(ep.pinnedCertSha256?.takeIf { it.isNotBlank() }) {
                        "Pinned TLS endpoint is missing its certificate fingerprint"
                    }
                    BackupManager.normalizeBackupPin(rawPin)
                }
                EndpointTlsMode.SYSTEM_DEFAULT -> null
            }
            ServerEndpoint(
                id = cleanId,
                label = ep.label.trim(),
                url = normalizedUrl,
                enabled = ep.enabled,
                allowInsecureHttp = ep.allowInsecureHttp,
                tlsMode = tlsMode,
                pinnedCertSha256 = formattedPin,
                networkScope = networkScope,
            )
        }
        require(normalizedEndpoints.any { it.enabled }) { "Backup server must have at least one enabled endpoint" }
        if (canonicalKeys.distinct().size != canonicalKeys.size) {
            throw DuplicateServerUrlsException("Backup contains duplicate server URLs")
        }
        val cleanPreferredId = preferredEndpointId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanPreferredId != null) {
            require(normalizedEndpoints.any { it.id == cleanPreferredId }) {
                "Backup preferredEndpointId does not match any server endpoint"
            }
        }
        val compatPrimary = normalizedEndpoints.first().url
        val compatFallbacks = normalizedEndpoints.drop(1).map { it.url }.toImmutableList()
        val compatAllowHttp = normalizedEndpoints.any { it.allowInsecureHttp }
        val compatPin = deriveCompatTopLevelPin(normalizedEndpoints)

        return ServerBackupEntry(
            config = ServerConfig(
                id = serverId,
                name = name,
                primaryUrl = compatPrimary,
                fallbackUrl = compatFallbacks.firstOrNull(),
                fallbackUrls = compatFallbacks,
                username = username,
                authMode = resolvedAuth,
                kind = resolvedKind,
                isActive = isActive,
                allowInsecureHttp = compatAllowHttp,
                pinnedCertSha256 = compatPin,
                musicFolderId = musicFolderId,
                capabilities = capabilities.toDomain(),
                endpoints = normalizedEndpoints,
                routeMode = routeMode,
                preferredEndpointId = cleanPreferredId,
                backgroundCatalogSyncEnabled = backgroundCatalogSyncEnabled,
            ),
            credential = credential,
        )
    }

    val resolvedFallbacks = fallbackUrls.ifEmpty { listOfNotNull(fallbackUrl) }.toImmutableList()
    return ServerBackupEntry(
        config = ServerConfig(
            id = serverId,
            name = name,
            primaryUrl = primaryUrl,
            fallbackUrl = resolvedFallbacks.firstOrNull(),
            fallbackUrls = resolvedFallbacks,
            username = username,
            authMode = resolvedAuth,
            kind = resolvedKind,
            isActive = isActive,
            allowInsecureHttp = allowInsecureHttp,
            pinnedCertSha256 = pinnedCertSha256,
            musicFolderId = musicFolderId,
            capabilities = capabilities.toDomain(),
            routeMode = routeMode,
            preferredEndpointId = preferredEndpointId?.trim()?.takeIf { it.isNotEmpty() },
            backgroundCatalogSyncEnabled = backgroundCatalogSyncEnabled,
        ),
        credential = credential,
    )
}

private fun deriveCompatTopLevelPin(endpoints: List<ServerEndpoint>): String? {
    val httpsEndpoints = endpoints.filter { it.url.startsWith("https://", ignoreCase = true) }
    if (httpsEndpoints.isEmpty()) return null
    val pins = httpsEndpoints.map { ep -> if (ep.hasPinnedCertificate) ep.pinnedCertSha256 else null }
    return pins.distinct().singleOrNull()
}

private fun BackupServerCapabilities.toDomain(): OpenSubsonicCapabilities = OpenSubsonicCapabilities(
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

internal data class ValidatedBackupRestorePlan(
    val schemaVersion: Int,
    val themeMode: AmThemeMode,
    val glassTierName: String,
    val wifiProfile: TranscodeProfile,
    val cellularProfile: TranscodeProfile,
    val replayGainMode: ReplayGainMode,
    val replayGainPreAmpDb: Double,
    val crossfadeDurationSec: Int,
    val directBypass: Boolean?,
    val lyricsShowTranslation: Boolean,
    val lyricsShowRomanization: Boolean,
    val lyricsEnableLrcLib: Boolean,
    val lyricsEnableAmllTtmlDb: Boolean,
    val otherCacheLimitMb: Int? = null,
    val cacheRefreshPreset: CacheRefreshPreset? = null,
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
