package com.amplayer.navidrome.automation.streaming

import com.amplayer.navidrome.backup.BackupSectionSelection
import java.util.Locale

/**
 * Parsed Backup v6 streaming query options decoupled from deprecated `listening` profiles.
 */
data class ParsedBackupStreamingOptions(
    val selection: BackupSectionSelection,
    val requestedSectionKeys: Set<String>,
    val ignoredLegacySections: Set<String> = emptySet(),
    val includeLocalScripts: Boolean = false,
)

/**
 * Parses `sections` and `include_local_scripts` query parameters for ADB streaming backup
 * export/import without depending on the removed `listening` section.
 */
object AdbBackupSectionParser {

    const val QUERY_SECTIONS: String = "sections"
    const val QUERY_INCLUDE_LOCAL_SCRIPTS: String = "include_local_scripts"

    private const val TOKEN_ALL: String = "all"

    private val LEGACY_IGNORED_TOKENS: Set<String> = setOf(
        "listening",
        "listening_profile",
        "listening_profiles",
    )

    private val ACTIVE_SECTION_ALIASES: Map<String, String> = mapOf(
        BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS to BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS,
        "appearance" to BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS,
        "prefs" to BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS,
        "preferences" to BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS,
        "ui" to BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS,
        BackupSectionSelection.SECTION_AUDIO_AND_HIFI to BackupSectionSelection.SECTION_AUDIO_AND_HIFI,
        "audio" to BackupSectionSelection.SECTION_AUDIO_AND_HIFI,
        "hifi" to BackupSectionSelection.SECTION_AUDIO_AND_HIFI,
        "playback" to BackupSectionSelection.SECTION_AUDIO_AND_HIFI,
        BackupSectionSelection.SECTION_SERVERS to BackupSectionSelection.SECTION_SERVERS,
        "server" to BackupSectionSelection.SECTION_SERVERS,
        BackupSectionSelection.SECTION_LOCAL_FOLDERS to BackupSectionSelection.SECTION_LOCAL_FOLDERS,
        "local" to BackupSectionSelection.SECTION_LOCAL_FOLDERS,
        "local_folder" to BackupSectionSelection.SECTION_LOCAL_FOLDERS,
        "folders" to BackupSectionSelection.SECTION_LOCAL_FOLDERS,
        BackupSectionSelection.SECTION_PLUGINS to BackupSectionSelection.SECTION_PLUGINS,
        "plugin" to BackupSectionSelection.SECTION_PLUGINS,
    )

    val ACTIVE_EXPORTABLE_SECTIONS: Set<String> = linkedSetOf(
        BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS,
        BackupSectionSelection.SECTION_AUDIO_AND_HIFI,
        BackupSectionSelection.SECTION_SERVERS,
        BackupSectionSelection.SECTION_LOCAL_FOLDERS,
        BackupSectionSelection.SECTION_PLUGINS,
    )

    fun parse(queryParams: Map<String, String>): ParsedBackupStreamingOptions {
        val includeLocalScripts = parseBooleanParam(queryParams[QUERY_INCLUDE_LOCAL_SCRIPTS])
        val rawSections = queryParams[QUERY_SECTIONS]?.trim()
        if (rawSections.isNullOrEmpty() || rawSections.equals(TOKEN_ALL, ignoreCase = true)) {
            return buildOptions(
                sectionKeys = ACTIVE_EXPORTABLE_SECTIONS,
                ignoredLegacy = emptySet(),
                includeLocalScripts = includeLocalScripts,
            )
        }

        val tokens = rawSections
            .split(',')
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            return buildOptions(
                sectionKeys = ACTIVE_EXPORTABLE_SECTIONS,
                ignoredLegacy = emptySet(),
                includeLocalScripts = includeLocalScripts,
            )
        }

        val resolved = LinkedHashSet<String>()
        val ignoredLegacy = LinkedHashSet<String>()
        for (token in tokens) {
            when {
                token == TOKEN_ALL -> resolved.addAll(ACTIVE_EXPORTABLE_SECTIONS)
                token in LEGACY_IGNORED_TOKENS -> ignoredLegacy.add(token)
                else -> {
                    val mapped = ACTIVE_SECTION_ALIASES[token]
                        ?: throw IllegalArgumentException(
                            "invalid_backup_section: Unsupported backup section '$token'",
                        )
                    resolved.add(mapped)
                }
            }
        }

        if (resolved.isEmpty()) {
            throw IllegalArgumentException(
                "no_active_backup_sections: No active backup sections selected (deprecated sections ignored: ${ignoredLegacy.joinToString(",")})",
            )
        }

        return buildOptions(
            sectionKeys = resolved,
            ignoredLegacy = ignoredLegacy,
            includeLocalScripts = includeLocalScripts,
        )
    }

    fun parseBooleanParam(raw: String?): Boolean {
        val normalized = raw?.trim()?.lowercase(Locale.ROOT) ?: return false
        return when (normalized) {
            "true", "1", "yes" -> true
            "false", "0", "no", "" -> false
            else -> throw IllegalArgumentException(
                "invalid_boolean_param: Expected true|false, got '$raw'",
            )
        }
    }

    fun buildSelection(
        sectionKeys: Set<String>,
        includeLocalScripts: Boolean,
    ): BackupSectionSelection {
        val pluginsSelected = BackupSectionSelection.SECTION_PLUGINS in sectionKeys
        // Construct via None.copy(...) so removed optional fields stay false across branch merges.
        return BackupSectionSelection.None.copy(
            appearanceAndPrefs = BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS in sectionKeys,
            audioAndHiFi = BackupSectionSelection.SECTION_AUDIO_AND_HIFI in sectionKeys,
            servers = BackupSectionSelection.SECTION_SERVERS in sectionKeys,
            localFolders = BackupSectionSelection.SECTION_LOCAL_FOLDERS in sectionKeys,
            plugins = pluginsSelected,
            includeLocalPluginScripts = pluginsSelected && includeLocalScripts,
            includeSelfHostedPluginCredentials = false,
        )
    }

    private fun buildOptions(
        sectionKeys: Set<String>,
        ignoredLegacy: Set<String>,
        includeLocalScripts: Boolean,
    ): ParsedBackupStreamingOptions = ParsedBackupStreamingOptions(
        selection = buildSelection(sectionKeys = sectionKeys, includeLocalScripts = includeLocalScripts),
        requestedSectionKeys = sectionKeys.toSet(),
        ignoredLegacySections = ignoredLegacy.toSet(),
        includeLocalScripts = includeLocalScripts,
    )
}
