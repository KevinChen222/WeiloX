package com.amplayer.navidrome.backup

import android.content.Context
import android.net.Uri
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.network.ServerBackupEntry
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.local.LocalScannerConfig
import java.io.InputStream
import kotlinx.serialization.Serializable

/**
 * Versioned SAF backup.
 * - v1: Preferences only (server list is reference-only without credentials).
 * - v2: Portable plaintext server credentials with ordered fallback URLs and server-wide TLS/HTTP.
 * - v3: Multi-endpoint per-route metadata (labels, order, network scope, per-route HTTP & TOFU TLS),
 *   route selection mode (`routeMode`, `preferredEndpointId`), plus Other Cache quota & refresh preset.
 * - v4: Per-server local listening behavior profile (90-day recommendation events + all permanent
 *   `DISLIKE` records) mapped by both `serverId` and canonical server key for cross-device restore.
 * - v5: Secret-free installed plugin metadata manifest (`pluginId`, `name`, `srcUrl`, `version`,
 *   `enabled`, `attachedEnhancerId`, `kind`, and opt-in local `.js` / `.zip` bodies) — NEVER
 *   includes cookies, tokens, or `userVariables`.
 * - v6: Multi-instance plugin metadata (`packageId`, `instanceId`, `instanceName`,
 *   `supportsMultiInstance`), deduplicated `localPackageBase64` across sibling instances, and
 *   non-sensitive per-instance `ENDPOINT_LIST` / route / TOFU metadata. Default exports never
 *   include passwords, API keys, cookies, `env.storage`, or session tokens.
 */
@Serializable
data class AmPlayerBackupPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long = 0L,
    val themeModeName: String = "SYSTEM",
    val glassTierName: String = "ULTRA_LIQUID_GLASS",
    val wifiProfileKey: String = "raw:0",
    val cellularProfileKey: String = "opus:160",
    val streamingQualityCeilingKey: String? = null,
    val replayGainModeName: String = "AUTO",
    val replayGainPreAmpDb: Double = 0.0,
    val crossfadeDurationSec: Int = 0,
    val crossfadeModeName: String? = null,
    val lyricsShowTranslation: Boolean = true,
    val lyricsShowRomanization: Boolean = false,
    val lyricsEnableLrcLib: Boolean = false,
    val lyricsEnableAmllTtmlDb: Boolean = false,
    val otherCacheLimitMb: Int? = null,
    val cacheRefreshPresetName: String? = null,
    val imageCacheLimitMb: Int? = null,
    val servers: List<BackupServerProfile> = emptyList(),
    val directBypass: Boolean? = null,
    val listeningProfiles: List<BackupListeningProfile> = emptyList(),
    val plugins: List<PluginBackupEntry> = emptyList(),
    val includedSections: Set<String>? = null,
    val audioCacheLimitMb: Int? = null,
    val outputBackendPreferenceName: String? = null,
    val bufferProfileName: String? = null,
    val dsdOutputModeName: String? = null,
    val perDeviceProfilesEnabled: Boolean? = null,
    val localScannerConfig: LocalScannerConfig? = null,
    val swipeRightAction: String? = null,
    val swipeLeftAction: String? = null,
    val homeSectionOrder: List<String>? = null,
    val hiddenHomeSections: List<String>? = null,
    val pluginHomeSectionOrders: Map<String, List<String>>? = null,
    val cloudQueueSyncEnabled: Boolean? = null,
    val cloudQueueAutoResumeEnabled: Boolean? = null,
    val predictiveBackEnabled: Boolean? = null,
    val pinnedBottomBarTabs: List<String>? = null,
    val includePrereleaseUpdates: Boolean? = null,
    val artistPageStyle: String? = null,
    val pluginInstanceConfigs: List<BackupPluginInstanceConfig> = emptyList(),
) {
    companion object {
        const val LEGACY_V1_SCHEMA_VERSION = 1
        const val V2_SCHEMA_VERSION = 2
        const val V3_SCHEMA_VERSION = 3
        const val V4_SCHEMA_VERSION = 4
        const val V5_SCHEMA_VERSION = 5
        const val CURRENT_SCHEMA_VERSION = 6
    }
}

@Serializable
data class BackupListeningProfile(
    val serverId: String? = null,
    val serverName: String = "",
    val serverKindName: String = ServerKind.SUBSONIC.name,
    val canonicalServerKey: String? = null,
    val events: List<BackupListenEvent> = emptyList(),
) {
    override fun toString(): String =
        "BackupListeningProfile(serverId=$serverId, serverKindName=$serverKindName, eventCount=${events.size})"
}

@Serializable
data class BackupListenEvent(
    val id: String,
    val songId: String,
    val at: Long,
    val heardMs: Long = 0L,
    val outcome: String,
)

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
        val fullPayload: AmPlayerBackupPayload,
        val primaryOnlyV2Payload: AmPlayerBackupPayload,
        val issues: List<V2ServerDowngradeIssue>,
    ) : V2ExportAssessment
}

/**
 * Public facade for encoding, decoding, validating, migrating, and restoring WeiloX v1–v6 backups.
 *
 * Delegates wire encoding/stream bounds to [BackupArchiveCodec] and schema v1–v6 validation &
 * section migration rules to [BackupSectionMigrators].
 */
object BackupManager {
    internal const val MAX_BACKUP_BYTES = 16 * 1024 * 1024
    internal const val MAX_PLUGIN_SCRIPT_CHARS = 2 * 1024 * 1024
    internal const val MAX_PLUGIN_PACKAGE_BYTES = 2 * 1024 * 1024
    internal const val MAX_PLUGIN_PACKAGE_BASE64_CHARS = 2_796_204

    fun encode(payload: AmPlayerBackupPayload): String =
        BackupArchiveCodec.encode(payload)

    fun decode(rawJson: String): Result<AmPlayerBackupPayload> =
        BackupArchiveCodec.decode(rawJson)

    suspend fun withServers(
        payload: AmPlayerBackupPayload,
        repository: ServerRepository,
    ): AmPlayerBackupPayload =
        BackupSectionMigrators.withServers(payload, repository)

    internal fun filterAndNormalizeServersForBackup(
        entries: List<ServerBackupEntry>,
        includeSubsonic: Boolean,
        includeLocalFolders: Boolean,
        includePlugins: Boolean,
    ): List<ServerBackupEntry> = BackupSectionMigrators.filterAndNormalizeServersForBackup(
        entries = entries,
        includeSubsonic = includeSubsonic,
        includeLocalFolders = includeLocalFolders,
        includePlugins = includePlugins,
    )

    internal fun toBackupProfiles(entries: List<ServerBackupEntry>): List<BackupServerProfile> =
        BackupSectionMigrators.toBackupProfiles(entries)

    fun assessV2Export(v3Payload: AmPlayerBackupPayload): V2ExportAssessment =
        BackupSectionMigrators.assessV2Export(v3Payload)

    internal fun validateServers(payload: AmPlayerBackupPayload) =
        BackupSectionMigrators.validateServers(payload)

    internal fun prepareRestorePlan(payload: AmPlayerBackupPayload): ValidatedBackupRestorePlan =
        BackupSectionMigrators.prepareRestorePlan(payload)

    suspend fun restoreServers(payload: AmPlayerBackupPayload, repository: ServerRepository) =
        BackupSectionMigrators.restoreServers(payload, repository)

    internal suspend fun restoreValidatedServers(
        entries: List<ServerBackupEntry>,
        repository: ServerRepository,
    ) = BackupSectionMigrators.restoreValidatedServers(entries, repository)

    internal fun computeCanonicalServerKey(
        kind: ServerKind,
        primaryUrl: String,
        username: String,
    ): String? = BackupSectionMigrators.computeCanonicalServerKey(
        kind = kind,
        primaryUrl = primaryUrl,
        username = username,
    )

    internal fun computeAllCanonicalServerKeys(config: ServerConfig): Set<String> =
        BackupSectionMigrators.computeAllCanonicalServerKeys(config)

    internal fun resolveListeningProfileTargetServerId(
        profile: ValidatedListeningProfile,
        targetServers: List<ServerConfig>,
    ): ServerId? = BackupSectionMigrators.resolveListeningProfileTargetServerId(
        profile = profile,
        targetServers = targetServers,
    )

    fun writeToUri(context: Context, uri: Uri, payload: AmPlayerBackupPayload): Result<Unit> =
        BackupArchiveCodec.writeToUri(context, uri, payload)

    fun readFromUri(context: Context, uri: Uri): Result<AmPlayerBackupPayload> =
        BackupArchiveCodec.readFromUri(context, uri)

    internal fun readFromStream(stream: InputStream): Result<AmPlayerBackupPayload> =
        BackupArchiveCodec.readFromStream(stream)

    internal fun normalizeBackupPin(rawPin: String): String =
        BackupSectionMigrators.normalizeBackupPin(rawPin)
}
