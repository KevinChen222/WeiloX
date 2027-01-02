package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.network.ServerBackupEntry
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.network.ServerUrlNormalizer
import com.amplayer.navidrome.core.network.normalizeAndValidateServerBackup
import com.amplayer.navidrome.core.network.tls.CertificateFingerprint
import com.amplayer.navidrome.core.network.validateServerBackup
import java.util.Base64
import java.util.Locale

/**
 * Schema v1–v6 section validators and server profile converters.
 */
internal object BackupSectionMigrators {
    private const val LEGACY_SCHEMA_VERSION = AmPlayerBackupPayload.LEGACY_V1_SCHEMA_VERSION
    private val sha256HexRegex = Regex("[0-9A-F]{64}")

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
        entries.also(::validateServerBackup).map { it.toBackupServerProfile() }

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
        val playPauseFadeDurationMs = payload.playPauseFadeDurationMs?.let { durationMs ->
            require(durationMs in PlaybackSettings.MIN_PLAY_PAUSE_FADE_MS..PlaybackSettings.MAX_PLAY_PAUSE_FADE_MS) {
                "Backup playPauseFadeDurationMs is out of range"
            }
            PlaybackSettings.sanitizePlayPauseFadeDurationMs(durationMs)
        }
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
        val artistPageStyle = payload.artistPageStyle
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(::decodeBackupArtistPageStyle)
        val disabledScrobbleServerIds = payload.disabledScrobbleServerIds?.let { rawList ->
            rawList.asSequence()
                .map { it.replace('\n', ' ').replace('\r', ' ').trim() }
                .filter { it.isNotEmpty() && it.length <= 128 }
                .distinct()
                .take(256)
                .toCollection(LinkedHashSet())
        }
        val parametricEq = payload.parametricEq?.let(::decodeBackupParametricEq)
        val serverEntries = validatedEntries(payload)
        val plugins = validatedPlugins(payload)
        val instanceConfigs = BackupV6PluginCodec.validateInstanceConfigs(payload)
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
            playPauseFadeEnabled = payload.playPauseFadeEnabled,
            playPauseFadeDurationMs = playPauseFadeDurationMs,
            directBypass = payload.directBypass,
            audioCacheLimitMb = audioCacheLimitMb,
            outputBackendPreference = outputBackendPreference,
            bufferProfile = bufferProfile,
            dsdOutputMode = dsdOutputMode,
            pauseOnDirectOutputFailure = payload.pauseOnDirectOutputFailure,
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
            artistPageStyle = artistPageStyle,
            animatedArtworkEnabled = payload.animatedArtworkEnabled,
            animatedArtworkWifiOnly = payload.animatedArtworkWifiOnly,
            animatedArtworkExternalEnabled = payload.animatedArtworkExternalEnabled,
            scrobbleHistorySyncEnabled = payload.scrobbleHistorySyncEnabled,
            disabledScrobbleServerIds = disabledScrobbleServerIds,
            parametricEq = parametricEq,
            serverEntries = serverEntries,
            localScannerConfig = payload.localScannerConfig,
            plugins = plugins,
            pluginInstanceConfigs = instanceConfigs,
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
            payload.servers.map { it.toServerBackupEntry(schemaVersion = payload.schemaVersion) },
        )
    }

    private fun validatedPlugins(payload: AmPlayerBackupPayload): List<PluginBackupEntry> {
        if (payload.schemaVersion < AmPlayerBackupPayload.V5_SCHEMA_VERSION || payload.plugins.isEmpty()) {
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
            val resolvedPackageId = entry.packageId?.trim()?.takeIf { it.isNotEmpty() }
            val resolvedInstanceId = entry.instanceId?.trim()?.takeIf { it.isNotEmpty() }
                ?: cleanId.substringAfter(ServerId.INSTANCE_SEPARATOR, "").takeIf { it.isNotEmpty() }
            val resolvedInstanceName = entry.instanceName?.trim()?.takeIf { it.isNotEmpty() }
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
                packageId = resolvedPackageId,
                instanceId = resolvedInstanceId,
                instanceName = resolvedInstanceName,
                supportsMultiInstance = entry.supportsMultiInstance || resolvedInstanceId != null,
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
            ServerUrlNormalizer.canonicalEndpointKey(url, allowInsecureHttp = true)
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

    fun normalizeBackupPin(rawPin: String): String {
        val normalized = CertificateFingerprint.normalize(rawPin)
        require(sha256HexRegex.matches(normalized)) { "Invalid certificate fingerprint in backup" }
        return CertificateFingerprint.formatColonHex(normalized)
    }
}
