package com.amplayer.navidrome.backup

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.ServerKind

/**
 * User-selectable 6-category checklist governing both Backup v6 export and partial restore.
 *
 * Unchecked sections are omitted/sanitized on export (zero credentials exported when [servers] is
 * `false`; zero local script bodies exported unless both [plugins] and [includeLocalPluginScripts]
 * are `true`; zero self-hosted plugin credentials exported unless both [plugins] and
 * [includeSelfHostedPluginCredentials] are `true`) and left completely untouched on the target
 * device during restore.
 */
@Immutable
data class BackupSectionSelection(
    val appearanceAndPrefs: Boolean = true,
    val audioAndHiFi: Boolean = true,
    val servers: Boolean = true,
    val localFolders: Boolean = true,
    val plugins: Boolean = true,
    val includeLocalPluginScripts: Boolean = false,
    val listeningProfiles: Boolean = true,
    val includeSelfHostedPluginCredentials: Boolean = false,
) {
    /** True when at least one of the 6 top-level backup categories is selected. */
    val hasAnySelected: Boolean
        get() = appearanceAndPrefs ||
            audioAndHiFi ||
            servers ||
            localFolders ||
            plugins ||
            listeningProfiles

    /** True when all 6 top-level categories are selected. */
    val allTopLevelSelected: Boolean
        get() = appearanceAndPrefs &&
            audioAndHiFi &&
            servers &&
            localFolders &&
            plugins &&
            listeningProfiles

    /** Local script export is strictly gated behind [plugins] being enabled. */
    val effectiveIncludeLocalPluginScripts: Boolean
        get() = plugins && includeLocalPluginScripts

    /** Self-hosted `ENDPOINT_LIST` plugin credential export is strictly gated behind [plugins]. */
    val effectiveIncludeSelfHostedPluginCredentials: Boolean
        get() = plugins && includeSelfHostedPluginCredentials

    /** Encodes selected top-level categories into stable wire keys for [AmPlayerBackupPayload.includedSections]. */
    fun toIncludedSectionKeys(): Set<String> = buildSet {
        if (appearanceAndPrefs) add(SECTION_APPEARANCE_AND_PREFS)
        if (audioAndHiFi) add(SECTION_AUDIO_AND_HIFI)
        if (servers) add(SECTION_SERVERS)
        if (localFolders) add(SECTION_LOCAL_FOLDERS)
        if (plugins) add(SECTION_PLUGINS)
        if (listeningProfiles) add(SECTION_LISTENING_PROFILES)
    }

    /** Intersects this selection with [available], preserving [includeLocalPluginScripts] only when plugins remain selected. */
    fun intersect(available: BackupSectionSelection): BackupSectionSelection {
        val nextPlugins = plugins && available.plugins
        return BackupSectionSelection(
            appearanceAndPrefs = appearanceAndPrefs && available.appearanceAndPrefs,
            audioAndHiFi = audioAndHiFi && available.audioAndHiFi,
            servers = servers && available.servers,
            localFolders = localFolders && available.localFolders,
            plugins = nextPlugins,
            includeLocalPluginScripts = nextPlugins && includeLocalPluginScripts,
            listeningProfiles = listeningProfiles && available.listeningProfiles,
            includeSelfHostedPluginCredentials = nextPlugins && includeSelfHostedPluginCredentials,
        )
    }

    companion object {
        const val SECTION_APPEARANCE_AND_PREFS: String = "appearance_and_prefs"
        const val SECTION_AUDIO_AND_HIFI: String = "audio_and_hifi"
        const val SECTION_SERVERS: String = "servers"
        const val SECTION_LOCAL_FOLDERS: String = "local_folders"
        const val SECTION_PLUGINS: String = "plugins"
        const val SECTION_LISTENING_PROFILES: String = "listening_profiles"

        val ALL_SECTION_KEYS: Set<String> = setOf(
            SECTION_APPEARANCE_AND_PREFS,
            SECTION_AUDIO_AND_HIFI,
            SECTION_SERVERS,
            SECTION_LOCAL_FOLDERS,
            SECTION_PLUGINS,
            SECTION_LISTENING_PROFILES,
        )

        val All: BackupSectionSelection = BackupSectionSelection()

        val None: BackupSectionSelection = BackupSectionSelection(
            appearanceAndPrefs = false,
            audioAndHiFi = false,
            servers = false,
            localFolders = false,
            plugins = false,
            includeLocalPluginScripts = false,
            listeningProfiles = false,
        )
    }
}

/**
 * Live item counts displayed inside the Mochi Export Options sheet before launching SAF export.
 */
@Immutable
data class BackupExportCounts(
    val remoteServerCount: Int = 0,
    val totalRemoteEndpointCount: Int = 0,
    val localFolderCount: Int = 0,
    val pluginCount: Int = 0,
    val localOnlyPluginCount: Int = 0,
    val listeningEventCount: Int = 0,
    val selfHostedPluginCount: Int = 0,
) {
    val hasLocalOnlyPlugins: Boolean
        get() = localOnlyPluginCount > 0

    val hasSelfHostedPlugins: Boolean
        get() = selfHostedPluginCount > 0
}

/**
 * Describes which backup categories are present in a decoded [AmPlayerBackupPayload], along with
 * item counts for the Mochi Restore Options sheet.
 *
 * Backward-compatible with v1–v6 backups whose [AmPlayerBackupPayload.includedSections] is `null`
 * (treated as containing every populated section in that schema version).
 */
@Immutable
data class BackupRestoreAvailability(
    val availableSelection: BackupSectionSelection,
    val remoteServerCount: Int = 0,
    val totalRemoteEndpointCount: Int = 0,
    val localFolderCount: Int = 0,
    val hasLocalScannerConfig: Boolean = false,
    val pluginCount: Int = 0,
    val embeddedLocalScriptCount: Int = 0,
    val listeningEventCount: Int = 0,
    val pluginInstanceConfigCount: Int = 0,
) {
    val hasAnyRestorableSection: Boolean
        get() = availableSelection.hasAnySelected
}

internal fun AmPlayerBackupPayload.computeRestoreAvailability(): BackupRestoreAvailability {
    val remoteServers = if (schemaVersion > AmPlayerBackupPayload.LEGACY_V1_SCHEMA_VERSION) {
        servers.filter { it.kindName == ServerKind.SUBSONIC.name }
    } else {
        emptyList()
    }
    val localFolderServers = if (schemaVersion > AmPlayerBackupPayload.LEGACY_V1_SCHEMA_VERSION) {
        servers.filter { it.kindName == ServerKind.LOCAL_FOLDER.name }
    } else {
        emptyList()
    }
    val totalEndpoints = remoteServers.sumOf { profile ->
        if (profile.endpoints.isNotEmpty()) {
            profile.endpoints.size
        } else {
            1 + profile.fallbackUrls.ifEmpty { listOfNotNull(profile.fallbackUrl) }.size
        }
    }
    val validPlugins = if (schemaVersion >= AmPlayerBackupPayload.V5_SCHEMA_VERSION) {
        plugins
    } else {
        emptyList()
    }
    val validInstanceConfigs = if (schemaVersion >= AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION) {
        pluginInstanceConfigs
    } else {
        emptyList()
    }
    val totalListeningEvents = if (schemaVersion >= AmPlayerBackupPayload.V4_SCHEMA_VERSION) {
        listeningProfiles.sumOf { it.events.size }
    } else {
        0
    }
    val hasScannerConfig = localScannerConfig != null

    val explicit = includedSections
    val hasAppearance = explicit == null || BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS in explicit
    val hasAudio = explicit == null || BackupSectionSelection.SECTION_AUDIO_AND_HIFI in explicit
    val hasServers = (explicit == null || BackupSectionSelection.SECTION_SERVERS in explicit) &&
        remoteServers.isNotEmpty()
    val hasLocalFolders = (explicit == null || BackupSectionSelection.SECTION_LOCAL_FOLDERS in explicit) &&
        (localFolderServers.isNotEmpty() || hasScannerConfig)
    val hasPlugins = (explicit == null || BackupSectionSelection.SECTION_PLUGINS in explicit) &&
        (validPlugins.isNotEmpty() || validInstanceConfigs.isNotEmpty())
    val hasListening = (explicit == null || BackupSectionSelection.SECTION_LISTENING_PROFILES in explicit) &&
        totalListeningEvents > 0

    return BackupRestoreAvailability(
        availableSelection = BackupSectionSelection(
            appearanceAndPrefs = hasAppearance,
            audioAndHiFi = hasAudio,
            servers = hasServers,
            localFolders = hasLocalFolders,
            plugins = hasPlugins,
            includeLocalPluginScripts = false,
            listeningProfiles = hasListening,
        ),
        remoteServerCount = remoteServers.size,
        totalRemoteEndpointCount = totalEndpoints,
        localFolderCount = localFolderServers.size,
        hasLocalScannerConfig = hasScannerConfig,
        pluginCount = validPlugins.size,
        embeddedLocalScriptCount = validPlugins.count {
            !it.localScriptSource.isNullOrBlank() || !it.localPackageBase64.isNullOrBlank()
        },
        listeningEventCount = totalListeningEvents,
        pluginInstanceConfigCount = validInstanceConfigs.size,
    )
}
