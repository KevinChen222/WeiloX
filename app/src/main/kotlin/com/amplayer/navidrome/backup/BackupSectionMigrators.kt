package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.recommendations.RecommendationListenEvent
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DsdOutputMode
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
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.subsonic.DuplicateServerUrlsException
import com.amplayer.navidrome.core.subsonic.ServerBackupEntry
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer
import com.amplayer.navidrome.core.subsonic.normalizeAndValidateServerBackup
import com.amplayer.navidrome.core.subsonic.tls.CertificateFingerprint
import com.amplayer.navidrome.core.subsonic.validateServerBackup
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.data.TrackSwipeAction
import com.amplayer.navidrome.local.LocalScannerConfig
import java.util.Base64
import java.util.Locale
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap

internal data class ValidatedListeningProfile(
    val serverId: ServerId?,
    val serverName: String,
    val serverKind: ServerKind,
    val canonicalServerKey: String?,
    val events: List<RecommendationListenEvent>,
)

internal data class ValidatedBackupRestorePlan(
    val schemaVersion: Int,
    val includedSections: Set<String>? = null,
    val availableSelection: BackupSectionSelection = BackupSectionSelection.All,
    val themeMode: AmThemeMode,
    val glassTierName: String,
    val wifiProfile: TranscodeProfile,
    val cellularProfile: TranscodeProfile,
    val streamingQualityCeiling: AudioQualityTier? = null,
    val replayGainMode: ReplayGainMode,
    val replayGainPreAmpDb: Double,
    val crossfadeDurationSec: Int,
    val crossfadeMode: CrossfadeMode? = null,
    val directBypass: Boolean?,
    val audioCacheLimitMb: Int? = null,
    val outputBackendPreference: AudioOutputBackendPreference? = null,
    val bufferProfile: AudioBufferProfile? = null,
    val dsdOutputMode: DsdOutputMode? = null,
    val perDeviceProfilesEnabled: Boolean? = null,
    val lyricsShowTranslation: Boolean,
    val lyricsShowRomanization: Boolean,
    val lyricsEnableLrcLib: Boolean,
    val lyricsEnableAmllTtmlDb: Boolean,
    val otherCacheLimitMb: Int? = null,
    val cacheRefreshPreset: CacheRefreshPreset? = null,
    val swipeRightAction: TrackSwipeAction? = null,
    val swipeLeftAction: TrackSwipeAction? = null,
    val homeSectionOrder: List<HomeSectionKey>? = null,
    val hiddenHomeSections: Set<HomeSectionKey>? = null,
    val pluginHomeSectionOrders: Map<String, List<String>>? = null,
    val cloudQueueSyncEnabled: Boolean? = null,
    val cloudQueueAutoResumeEnabled: Boolean? = null,
    val predictiveBackEnabled: Boolean? = null,
    val pinnedBottomBarTabs: List<AmTabDestination>? = null,
    val includePrereleaseUpdates: Boolean? = null,
    val serverEntries: List<ServerBackupEntry>,
    val localScannerConfig: LocalScannerConfig? = null,
    val listeningProfiles: List<ValidatedListeningProfile> = emptyList(),
    val plugins: List<PluginBackupEntry> = emptyList(),
) {
    override fun toString(): String =
        "ValidatedBackupRestorePlan(schemaVersion=$schemaVersion, serverCount=${serverEntries.size}, listeningProfileCount=${listeningProfiles.size}, pluginCount=${plugins.size})"
}

/**
 * Schema v1–v5 section validators, downgrade assessors, server profile converters, and
 * cross-device listening profile key matchers.
 */
internal object BackupSectionMigrators {
    private const val LEGACY_SCHEMA_VERSION = AmPlayerBackupPayload.LEGACY_V1_SCHEMA_VERSION
    private val sha256HexRegex = Regex("[0-9A-F]{64}")
    private val validListenOutcomes = setOf(
        DailyRecommendationListenEventEntity.QUALIFIED,
        DailyRecommendationListenEventEntity.COMPLETED,
        DailyRecommendationListenEventEntity.REPLAY,
        DailyRecommendationListenEventEntity.PLAY_NEXT,
        DailyRecommendationListenEventEntity.ADD_TO_PLAYLIST,
        DailyRecommendationListenEventEntity.MID_ABANDON,
        DailyRecommendationListenEventEntity.EARLY_SKIP,
        DailyRecommendationListenEventEntity.DISLIKE,
    )

    suspend fun withServers(
        payload: AmPlayerBackupPayload,
        repository: ServerRepository,
    ): AmPlayerBackupPayload = payload.copy(
        schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
        servers = toBackupProfiles(repository.exportBackupServers()),
    )

    fun filterAndNormalizeServersForBackup(
        entries: List<ServerBackupEntry>,
        includeSubsonic: Boolean,
        includeLocalFolders: Boolean,
        includePlugins: Boolean,
    ): List<ServerBackupEntry> {
        val filtered = entries.filter { entry ->
            when (entry.config.kind) {
                ServerKind.SUBSONIC -> includeSubsonic
                ServerKind.LOCAL_FOLDER -> includeLocalFolders
                ServerKind.PLUGIN -> includePlugins
            }
        }
        if (filtered.isEmpty()) return emptyList()
        val firstActiveIdx = filtered.indexOfFirst { it.config.isActive }.takeIf { it >= 0 } ?: 0
        return filtered.mapIndexed { index, entry ->
            val shouldBeActive = index == firstActiveIdx
            if (entry.config.isActive == shouldBeActive) {
                entry
            } else {
                entry.copy(config = entry.config.copy(isActive = shouldBeActive))
            }
        }
    }

    fun toBackupProfiles(entries: List<ServerBackupEntry>): List<BackupServerProfile> =
        entries.also(::validateServerBackup).map { it.toProfile() }

    fun assessV2Export(v3Payload: AmPlayerBackupPayload): V2ExportAssessment {
        val issues = mutableListOf<V2ServerDowngradeIssue>()
        val losslessServers = mutableListOf<BackupServerProfile>()
        val primaryOnlyServers = mutableListOf<BackupServerProfile>()

        for (profile in v3Payload.servers) {
            if (profile.kindName == ServerKind.PLUGIN.name) {
                // Legacy v2 backups have no concept of plugin sources.
                continue
            }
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

        if (losslessServers.isNotEmpty() && losslessServers.none { it.isActive }) {
            losslessServers[0] = losslessServers[0].copy(isActive = true)
        }
        if (primaryOnlyServers.isNotEmpty() && primaryOnlyServers.none { it.isActive }) {
            primaryOnlyServers[0] = primaryOnlyServers[0].copy(isActive = true)
        }

        val baseV2 = v3Payload.copy(
            schemaVersion = AmPlayerBackupPayload.V2_SCHEMA_VERSION,
            streamingQualityCeilingKey = null,
            crossfadeModeName = null,
            otherCacheLimitMb = null,
            cacheRefreshPresetName = null,
            imageCacheLimitMb = null,
            listeningProfiles = emptyList(),
            plugins = emptyList(),
            includedSections = null,
            audioCacheLimitMb = null,
            outputBackendPreferenceName = null,
            bufferProfileName = null,
            dsdOutputModeName = null,
            perDeviceProfilesEnabled = null,
            localScannerConfig = null,
            swipeRightAction = null,
            swipeLeftAction = null,
            homeSectionOrder = null,
            hiddenHomeSections = null,
            pluginHomeSectionOrders = null,
            cloudQueueSyncEnabled = null,
            cloudQueueAutoResumeEnabled = null,
            predictiveBackEnabled = null,
            pinnedBottomBarTabs = null,
            includePrereleaseUpdates = null,
        )
        return if (issues.isEmpty()) {
            V2ExportAssessment.Lossless(baseV2.copy(servers = losslessServers))
        } else {
            V2ExportAssessment.RequiresDecision(
                fullPayload = v3Payload.copy(schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION),
                primaryOnlyV2Payload = baseV2.copy(servers = primaryOnlyServers),
                issues = issues,
            )
        }
    }

    fun validateServers(payload: AmPlayerBackupPayload) {
        validatedEntries(payload)
    }

    fun prepareRestorePlan(payload: AmPlayerBackupPayload): ValidatedBackupRestorePlan {
        BackupArchiveCodec.requireSupportedVersion(payload.schemaVersion)
        payload.includedSections?.let { sections ->
            require(sections.isNotEmpty()) { "Backup includedSections must not be empty" }
            require(sections.all { it.isNotBlank() }) { "Backup includedSections must not contain blank entries" }
        }
        val themeMode = decodeBackupThemeMode(payload.themeModeName)
        val wifiProfile = parseBackupTranscodeProfile(payload.wifiProfileKey)
        val cellularProfile = parseBackupTranscodeProfile(payload.cellularProfileKey)
        val streamingQualityCeiling = payload.streamingQualityCeilingKey
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { raw ->
                requireNotNull(AudioQualityTier.fromWireKey(raw)) {
                    "Unsupported backup streamingQualityCeilingKey"
                }
            }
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
        val crossfadeMode = payload.crossfadeModeName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(::decodeBackupCrossfadeMode)
        val audioCacheLimitMb = payload.audioCacheLimitMb?.also { limit ->
            require(limit in PlaybackSettings.MIN_CACHE_SIZE_LIMIT_MB..PlaybackSettings.MAX_CACHE_SIZE_LIMIT_MB) {
                "Backup audioCacheLimitMb is out of range"
            }
        }
        val outputBackendPreference = payload.outputBackendPreferenceName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(::decodeBackupOutputBackendPreference)
        val bufferProfile = payload.bufferProfileName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(::decodeBackupBufferProfile)
        val dsdOutputMode = payload.dsdOutputModeName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(::decodeBackupDsdOutputMode)
        val otherCacheLimitMb = (payload.otherCacheLimitMb ?: payload.imageCacheLimitMb)?.also { limit ->
            require(limit in OtherCacheQuotaAllocation.MIN_LIMIT_MB..OtherCacheQuotaAllocation.MAX_LIMIT_MB) {
                "Backup otherCacheLimitMb is out of range"
            }
        }
        val cacheRefreshPreset = payload.cacheRefreshPresetName?.let(::decodeBackupCacheRefreshPreset)
        val swipeRightAction = payload.swipeRightAction
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { decodeBackupTrackSwipeAction(it, "swipeRightAction") }
        val swipeLeftAction = payload.swipeLeftAction
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { decodeBackupTrackSwipeAction(it, "swipeLeftAction") }
        val homeSectionOrder = payload.homeSectionOrder
            ?.takeIf { it.isNotEmpty() }
            ?.let(::decodeBackupHomeSectionOrder)
        val hiddenHomeSections = payload.hiddenHomeSections
            ?.let(::decodeBackupHiddenHomeSections)
        val pluginHomeSectionOrders = payload.pluginHomeSectionOrders
            ?.let(::decodeBackupPluginHomeSectionOrders)
        val pinnedBottomBarTabs = payload.pinnedBottomBarTabs
            ?.let(::decodeBackupPinnedBottomBarTabs)
        val serverEntries = validatedEntries(payload)
        val listeningProfiles = validatedListeningProfiles(payload)
        val plugins = validatedPlugins(payload)
        val availability = payload.computeRestoreAvailability()
        return ValidatedBackupRestorePlan(
            schemaVersion = payload.schemaVersion,
            includedSections = payload.includedSections,
            availableSelection = availability.availableSelection,
            themeMode = themeMode,
            glassTierName = payload.glassTierName,
            wifiProfile = wifiProfile,
            cellularProfile = cellularProfile,
            streamingQualityCeiling = streamingQualityCeiling,
            replayGainMode = replayGainMode,
            replayGainPreAmpDb = payload.replayGainPreAmpDb,
            crossfadeDurationSec = payload.crossfadeDurationSec,
            crossfadeMode = crossfadeMode,
            directBypass = payload.directBypass,
            audioCacheLimitMb = audioCacheLimitMb,
            outputBackendPreference = outputBackendPreference,
            bufferProfile = bufferProfile,
            dsdOutputMode = dsdOutputMode,
            perDeviceProfilesEnabled = payload.perDeviceProfilesEnabled,
            lyricsShowTranslation = payload.lyricsShowTranslation,
            lyricsShowRomanization = payload.lyricsShowRomanization,
            lyricsEnableLrcLib = payload.lyricsEnableLrcLib,
            lyricsEnableAmllTtmlDb = payload.lyricsEnableAmllTtmlDb,
            otherCacheLimitMb = otherCacheLimitMb,
            cacheRefreshPreset = cacheRefreshPreset,
            swipeRightAction = swipeRightAction,
            swipeLeftAction = swipeLeftAction,
            homeSectionOrder = homeSectionOrder,
            hiddenHomeSections = hiddenHomeSections,
            pluginHomeSectionOrders = pluginHomeSectionOrders,
            cloudQueueSyncEnabled = payload.cloudQueueSyncEnabled,
            cloudQueueAutoResumeEnabled = payload.cloudQueueAutoResumeEnabled,
            predictiveBackEnabled = payload.predictiveBackEnabled,
            pinnedBottomBarTabs = pinnedBottomBarTabs,
            includePrereleaseUpdates = payload.includePrereleaseUpdates,
            serverEntries = serverEntries,
            localScannerConfig = payload.localScannerConfig,
            listeningProfiles = listeningProfiles,
            plugins = plugins,
        )
    }

    suspend fun restoreServers(payload: AmPlayerBackupPayload, repository: ServerRepository) {
        val entries = validatedEntries(payload)
        restoreValidatedServers(entries, repository)
    }

    suspend fun restoreValidatedServers(
        entries: List<ServerBackupEntry>,
        repository: ServerRepository,
    ) {
        if (entries.isNotEmpty()) repository.restoreBackupServers(entries)
    }

    private fun validatedEntries(payload: AmPlayerBackupPayload): List<ServerBackupEntry> {
        BackupArchiveCodec.requireSupportedVersion(payload.schemaVersion)
        // Version 1 listed servers for reference and did not preserve IDs or credentials.
        if (payload.schemaVersion == LEGACY_SCHEMA_VERSION) return emptyList()
        return normalizeAndValidateServerBackup(
            payload.servers.map { it.toEntry(schemaVersion = payload.schemaVersion) },
        )
    }

    private fun validatedListeningProfiles(payload: AmPlayerBackupPayload): List<ValidatedListeningProfile> {
        if (payload.schemaVersion < AmPlayerBackupPayload.V4_SCHEMA_VERSION || payload.listeningProfiles.isEmpty()) {
            return emptyList()
        }
        return payload.listeningProfiles.mapNotNull { profile ->
            val kind = requireNotNull(ServerKind.entries.find { it.name == profile.serverKindName }) {
                "Unsupported backup listening profile serverKindName"
            }
            val events = profile.events.map { ev ->
                val cleanId = ev.id.trim()
                val cleanSongId = ev.songId.trim()
                require(cleanId.isNotEmpty()) { "Backup listening event ID must not be blank" }
                require(cleanSongId.isNotEmpty()) { "Backup listening event songId must not be blank" }
                require(ev.at >= 0L) { "Backup listening event timestamp must be >= 0" }
                require(ev.heardMs >= 0L) { "Backup listening event heardMs must be >= 0" }
                require(ev.outcome in validListenOutcomes) { "Unsupported backup listening event outcome" }
                RecommendationListenEvent(
                    eventId = cleanId,
                    songId = cleanSongId,
                    occurredAtMs = ev.at,
                    heardMs = ev.heardMs,
                    earlySkip = ev.outcome == DailyRecommendationListenEventEntity.EARLY_SKIP,
                    outcome = ev.outcome,
                )
            }
            if (events.isEmpty()) return@mapNotNull null
            ValidatedListeningProfile(
                serverId = profile.serverId?.trim()?.takeIf(String::isNotEmpty)?.let(::ServerId),
                serverName = profile.serverName.trim(),
                serverKind = kind,
                canonicalServerKey = profile.canonicalServerKey?.trim()?.takeIf(String::isNotEmpty),
                events = events,
            )
        }
    }

    private fun validatedPlugins(payload: AmPlayerBackupPayload): List<PluginBackupEntry> {
        if (payload.schemaVersion < AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION || payload.plugins.isEmpty()) {
            return emptyList()
        }
        val seenIds = HashSet<String>(payload.plugins.size)
        return payload.plugins.map { entry ->
            val cleanId = entry.pluginId.trim()
            require(cleanId.isNotEmpty()) { "Backup plugin entry pluginId must not be blank" }
            require(seenIds.add(cleanId)) { "Backup contains duplicate plugin IDs" }
            val cleanSrcUrl = entry.srcUrl?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanSrcUrl != null) {
                val lower = cleanSrcUrl.lowercase(Locale.ROOT)
                require(lower.startsWith("https://") || lower.startsWith("http://")) {
                    "Backup plugin srcUrl must use http:// or https://"
                }
            }
            val cleanLocalScript = entry.localScriptSource?.takeIf { it.isNotBlank() }
            if (cleanLocalScript != null) {
                require(cleanLocalScript.length <= BackupManager.MAX_PLUGIN_SCRIPT_CHARS) {
                    "Backup plugin localScriptSource exceeds size limit"
                }
            }
            val cleanLocalPackage = entry.localPackageBase64?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanLocalPackage != null) {
                require(cleanLocalPackage.length <= BackupManager.MAX_PLUGIN_PACKAGE_BASE64_CHARS) {
                    "Backup plugin localPackageBase64 exceeds size limit"
                }
                val decodedBytes = runCatching { Base64.getDecoder().decode(cleanLocalPackage) }
                    .getOrElse {
                        throw IllegalArgumentException("Backup plugin localPackageBase64 is not valid Base64")
                    }
                require(decodedBytes.isNotEmpty() && decodedBytes.size <= BackupManager.MAX_PLUGIN_PACKAGE_BYTES) {
                    "Backup plugin localPackageBase64 decoded payload is out of range"
                }
            }
            PluginBackupEntry(
                pluginId = cleanId,
                name = entry.name.trim(),
                srcUrl = cleanSrcUrl,
                version = entry.version?.trim()?.takeIf { it.isNotEmpty() },
                enabled = entry.enabled,
                attachedEnhancerId = entry.attachedEnhancerId?.trim()?.takeIf { it.isNotEmpty() },
                kind = entry.kind,
                localScriptSource = cleanLocalScript,
                localPackageBase64 = cleanLocalPackage,
            )
        }
    }

    fun computeCanonicalServerKey(
        kind: ServerKind,
        primaryUrl: String,
        username: String,
    ): String? {
        if (kind != ServerKind.SUBSONIC) return null
        val user = username.trim().lowercase(Locale.ROOT)
        val url = primaryUrl.trim()
        if (user.isEmpty() || url.isEmpty()) return null
        val normalizedUrl = runCatching {
            SubsonicUrlNormalizer.canonicalEndpointKey(url, allowInsecureHttp = true)
        }.getOrElse {
            url.lowercase(Locale.ROOT).trimEnd('/')
        }
        return "$normalizedUrl|$user"
    }

    fun computeAllCanonicalServerKeys(config: ServerConfig): Set<String> {
        if (!config.isSubsonic) return emptySet()
        val urls = buildList {
            add(config.primaryUrl)
            config.resolvedEndpoints().forEach { add(it.url) }
            config.fallbackUrls.forEach { add(it) }
            config.fallbackUrl?.let { add(it) }
        }
        return urls.mapNotNull { url ->
            computeCanonicalServerKey(config.kind, url, config.username)
        }.toSet()
    }

    fun resolveListeningProfileTargetServerId(
        profile: ValidatedListeningProfile,
        targetServers: List<ServerConfig>,
    ): ServerId? {
        if (targetServers.isEmpty()) return null
        val sameKindServers = targetServers.filter { it.kind == profile.serverKind }
        if (sameKindServers.isEmpty()) return null

        if (profile.serverId != null) {
            sameKindServers.firstOrNull { it.id == profile.serverId }?.let { return it.id }
        }
        val key = profile.canonicalServerKey
        if (key != null && profile.serverKind != ServerKind.LOCAL_FOLDER) {
            sameKindServers.firstOrNull { config ->
                key in computeAllCanonicalServerKeys(config)
            }?.let { return it.id }
        }
        if (profile.serverKind == ServerKind.LOCAL_FOLDER) {
            sameKindServers.singleOrNull()?.let { return it.id }
            if (profile.serverName.isNotEmpty()) {
                sameKindServers.firstOrNull { it.name.equals(profile.serverName, ignoreCase = true) }
                    ?.let { return it.id }
            }
        }
        return null
    }

    fun normalizeBackupPin(rawPin: String): String {
        val normalized = CertificateFingerprint.normalize(rawPin)
        require(sha256HexRegex.matches(normalized)) { "Invalid certificate fingerprint in backup" }
        return CertificateFingerprint.formatColonHex(normalized)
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
}

private fun ServerBackupEntry.toProfile(): BackupServerProfile {
    val isNonSubsonic = !config.isSubsonic
    val resolvedEndpoints = if (isNonSubsonic) emptyList() else config.resolvedEndpoints()
    val primaryUrl = if (isNonSubsonic) {
        config.primaryUrl
    } else {
        resolvedEndpoints.firstOrNull()?.url ?: config.primaryUrl
    }
    val resolvedFallbacks = if (isNonSubsonic) {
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
    val compatAllowHttp = if (isNonSubsonic) false else resolvedEndpoints.any { it.allowInsecureHttp } || config.allowInsecureHttp
    val compatPin = if (isNonSubsonic) {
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

    if (resolvedKind == ServerKind.LOCAL_FOLDER || resolvedKind == ServerKind.PLUGIN) {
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
                backgroundCatalogSyncEnabled = if (resolvedKind == ServerKind.PLUGIN) false else backgroundCatalogSyncEnabled,
            ),
            credential = credential,
        )
    }

    val routeMode = if (schemaVersion >= AmPlayerBackupPayload.V3_SCHEMA_VERSION) {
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
