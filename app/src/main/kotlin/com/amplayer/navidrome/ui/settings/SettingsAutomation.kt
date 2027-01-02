package com.amplayer.navidrome.ui.settings

import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiTargetDescriptor
import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.NavigationNodeContributor
import com.amplayer.navidrome.core.automation.registry.NavigationNodeEdge
import com.amplayer.navidrome.core.automation.registry.TargetCatalogContributor
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Domain automation contributor for Settings L1 -> L2 -> L3 surfaces and reusable controls.
 */
@Singleton
class SettingsAutomationContributor @Inject constructor() :
    TargetCatalogContributor,
    NavigationNodeContributor {

    override val contributorId: String = "settings"

    override fun targets(): List<UiTargetDescriptor> = listOf(
        pageTarget("settings", "Settings root screen"),
        pageTarget("settings.local_scanner", "Local folder scanner rules subpage", via = listOf("settings")),
        UiTargetDescriptor(
            id = TARGET_LOCAL_SCANNER_INCREMENTAL_RESCAN,
            category = "settings",
            description = "Trigger incremental local folder rescan from scanner rules",
            supportedActions = listOf("read", UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.local_scanner"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_LOCAL_SCANNER_FULL_RESCAN,
            category = "settings",
            description = "Trigger full local folder rescan rebuilding all metadata from scanner rules",
            supportedActions = listOf("read", UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.local_scanner"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        pageTarget("settings.backup", "Backup and restore subpage", via = listOf("settings")),
        pageTarget("settings.appearance", "Appearance and personalization subpage", via = listOf("settings")),
        UiTargetDescriptor(
            id = TARGET_ANIMATED_ARTWORK_ENABLED,
            category = "settings",
            description = "Toggle Apple Music-style animated album artwork on Album Detail and full-screen Now Playing",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.appearance"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_ANIMATED_ARTWORK_WIFI_ONLY,
            category = "settings",
            description = "Restrict remote animated album artwork downloads to Wi-Fi networks",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.appearance"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_ANIMATED_ARTWORK_EXTERNAL_ENABLED,
            category = "settings",
            description = "Opt-in toggle for external animated album artwork metadata endpoint (default OFF)",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.appearance"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_ANIMATED_ARTWORK_EXTERNAL_URL,
            category = "settings",
            description = "Custom HTTP(S) external animated album artwork metadata endpoint input (human-only)",
            supportedActions = listOf("read", UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.appearance"),
            protectedFromMutation = true,
            type = AutomationTargetType.TEXT_FIELD.wireName,
        ),
        pageTarget("settings.personalization", "Settings personalization subpage", via = listOf("settings", "settings.appearance")),
        pageTarget("settings.appearance.assets", "Custom avatar and font subpage", via = listOf("settings", "settings.appearance")),
        UiTargetDescriptor(
            id = "settings.gestures.predictive_back",
            category = "settings",
            description = "Predictive back gesture toggle inside personalization settings",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.appearance", "settings.personalization"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.personalization.artist_page_style",
            category = "settings",
            description = "Artist page layout style selector (iOS 26 / iOS 27) inside personalization settings",
            params = listOf(
                UiTargetParamSpec(
                    name = "option",
                    type = "enum",
                    description = "Artist page layout style option",
                    allowedValues = listOf("ios26", "ios27"),
                ),
            ),
            supportedActions = listOf("read", UiNavActions.CLICK, UiNavActions.SET_OPTION, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.appearance", "settings.personalization"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_PLAY_PAUSE_FADE_ENABLED,
            category = "settings",
            description = "Play and pause fade-in/fade-out toggle inside personalization settings",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.appearance", "settings.personalization"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_PLAY_PAUSE_FADE_DURATION_MS,
            category = "settings",
            description = "Play and pause fade duration slider (50..1000 ms, step 50 ms) inside personalization settings",
            params = listOf(
                UiTargetParamSpec(
                    name = "value",
                    type = "float",
                    description = "Fade duration in milliseconds (50..1000, step 50) or normalized fraction (0.0..1.0)",
                    min = 0.0,
                    max = 1000.0,
                ),
            ),
            supportedActions = listOf("read", UiNavActions.SET_SLIDER, "set", UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.appearance", "settings.personalization"),
            type = AutomationTargetType.SLIDER.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_PLAY_PAUSE_FADE_RESET,
            category = "settings",
            description = "Reset play and pause fade duration to default 500 ms inside personalization settings",
            supportedActions = listOf("read", UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.appearance", "settings.personalization"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        pageTarget("settings.playback_audio", "Playback and audio quality subpage", via = listOf("settings")),
        UiTargetDescriptor(
            id = TARGET_SCROBBLE_HISTORY_SYNC,
            category = "settings",
            description = "Global master switch for syncing playback listening history (scrobble) to plugins and servers (default ON)",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.playback_audio"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        pageTarget("settings.hifi_dsp", "Hi-Fi audio and DSP settings subpage", via = listOf("settings", "settings.playback_audio")),
        pageTarget("settings.audio_output", "Audio output backend, buffer and DSD subpage", via = listOf("settings", "settings.playback_audio")),
        UiTargetDescriptor(
            id = TARGET_USB_EXCLUSIVE_TOGGLE,
            category = "settings",
            description = "Toggle USB DAC Exclusive direct output mode (default OFF)",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.playback_audio", "settings.audio_output"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_USB_DEVICE_PICKER,
            category = "settings",
            description = "Select or connect an attached USB Audio Class DAC (triggers system USB permission prompt)",
            supportedActions = listOf("read", UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.playback_audio", "settings.audio_output"),
            protectedFromMutation = true,
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_USB_RELEASE,
            category = "settings",
            description = "Release exclusive ownership of the connected USB DAC back to Android system audio",
            supportedActions = listOf("read", UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.playback_audio", "settings.audio_output"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_DSD_MODE,
            category = "settings",
            description = "DSD output mode preference (auto, prefer_native_dsd, prefer_dop, always_pcm)",
            params = listOf(
                UiTargetParamSpec(
                    name = "option",
                    type = "enum",
                    description = "DSD output mode wire key",
                    allowedValues = listOf("auto", "prefer_native_dsd", "prefer_dop", "always_pcm"),
                ),
            ),
            supportedActions = listOf("read", UiNavActions.CLICK, UiNavActions.SET_OPTION, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.playback_audio", "settings.audio_output"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_PAUSE_ON_DIRECT_FAIL,
            category = "settings",
            description = "Pause playback instead of converting to PCM when direct DSD or DoP output fails",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.playback_audio", "settings.audio_output"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        pageTarget("settings.lyrics", "Lyrics display, system and online sources subpage", via = listOf("settings")),
        pageTarget("settings.storage", "Offline downloads and cache storage subpage", via = listOf("settings")),
        UiTargetDescriptor(
            id = TARGET_ENCRYPTED_SEGMENT_CACHE_QUOTA,
            category = "settings",
            description = "Encrypted HLS transport segment cache quota selector (0=Off, 256, 512, 1024, 2048 MB)",
            params = listOf(
                UiTargetParamSpec(
                    name = "option",
                    type = "enum",
                    description = "Quota limit in MB (0 disables encrypted segment cache)",
                    allowedValues = listOf("0", "256", "512", "1024", "2048"),
                ),
            ),
            supportedActions = listOf("read", UiNavActions.CLICK, UiNavActions.SET_OPTION, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.storage"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_ENCRYPTED_SEGMENT_CACHE_CLEAR,
            category = "settings",
            description = "Clear isolated encrypted HLS segment cache directory",
            supportedActions = listOf("read", UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.storage"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_ENCRYPTED_SEGMENT_CACHE_USAGE,
            category = "settings",
            description = "Read-only byte usage indicator for encrypted HLS segment cache",
            supportedActions = listOf("read", UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.storage"),
            type = AutomationTargetType.CUSTOM.wireName,
        ),
        pageTarget("settings.system", "System compatibility and plugin diagnostics subpage", via = listOf("settings")),
        protectedAdbPageTarget("settings.adb_test_session", "ADB Test Session read-only status screen", via = listOf("settings")),
        protectedAdbPageTarget(
            "settings.adb_test_session.preauth_permissions",
            "ADB pre-authorization and core permissions read-only subpage",
            via = listOf("settings", "settings.adb_test_session"),
        ),
        protectedAdbPageTarget(
            "settings.adb_test_session.plugin_test_scope",
            "ADB plugin test scope read-only subpage",
            via = listOf("settings", "settings.adb_test_session"),
        ),
        protectedAdbPageTarget(
            "settings.adb_test_session.mcp_bridge",
            "ADB local MCP bridge read-only subpage",
            via = listOf("settings", "settings.adb_test_session"),
        ),
        protectedAdbPageTarget(
            "settings.adb_test_session.playlist_grants",
            "ADB playlist permissions and grants read-only subpage",
            via = listOf("settings", "settings.adb_test_session"),
        ),
        pageTarget("settings.about", "About WeiloX and app updates subpage", via = listOf("settings")),
        UiTargetDescriptor(
            id = "settings.about.check_updates",
            category = "settings",
            description = "Manually check GitHub Releases for app updates",
            supportedActions = listOf("read", UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.about"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.about.include_prereleases",
            category = "settings",
            description = "Toggle receiving GitHub Pre-release beta app updates",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.about"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = "app.update.dialog",
            category = "settings",
            description = "In-app update status and changelog dialog overlay",
            supportedActions = listOf("read", UiNavActions.DISMISS),
            supportedVia = listOf("settings", "settings.about"),
            type = AutomationTargetType.DIALOG.wireName,
        ),
        UiTargetDescriptor(
            id = "app.update.dialog.version",
            category = "settings",
            description = "Current or target version and release channel summary inside update dialog",
            supportedActions = listOf("read"),
            supportedVia = listOf("settings", "settings.about"),
            type = AutomationTargetType.CUSTOM.wireName,
        ),
        UiTargetDescriptor(
            id = "app.update.dialog.notes",
            category = "settings",
            description = "Scrollable Chinese release notes container inside update dialog",
            supportedActions = listOf("read", UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.about"),
            type = AutomationTargetType.LIST.wireName,
        ),
        UiTargetDescriptor(
            id = "app.update.dialog.dismiss",
            category = "settings",
            description = "Close, later, got-it, or cancel button inside update dialog",
            supportedActions = listOf("read", UiNavActions.CLICK),
            supportedVia = listOf("settings", "settings.about"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "app.update.dialog.confirm",
            category = "settings",
            description = "Primary update download, install, or permission action inside update dialog",
            supportedActions = listOf("read", UiNavActions.CLICK),
            supportedVia = listOf("settings", "settings.about"),
            protectedFromMutation = true,
            type = AutomationTargetType.BUTTON.wireName,
        ),
        backupTarget("settings.backup.export", "Open Backup v6 export options sheet", AutomationTargetType.BUTTON, listOf(UiNavActions.CLICK, UiNavActions.SCROLL)),
        backupTarget("settings.backup.import", "Open backup file picker to restore settings/plugins", AutomationTargetType.BUTTON, listOf(UiNavActions.CLICK, UiNavActions.SCROLL), protectedFromMutation = true),
        backupTarget("settings.backup.export.sheet", "Backup export category selection sheet", AutomationTargetType.DIALOG, listOf(UiNavActions.SCROLL)),
        backupTarget("settings.backup.export.toggle_all", "Select or deselect all backup export categories", AutomationTargetType.BUTTON, listOf(UiNavActions.CLICK)),
        backupSwitchTarget("settings.backup.export.section_appearance", "Include appearance and UI preferences in backup export"),
        backupSwitchTarget("settings.backup.export.section_audio", "Include audio, quality, and Hi-Fi settings in backup export"),
        backupSwitchTarget("settings.backup.export.section_servers", "Include legacy music server configurations in backup export", protectedFromMutation = true),
        backupSwitchTarget("settings.backup.export.section_local_folders", "Include local library folder entries in backup export"),
        backupSwitchTarget("settings.backup.export.section_plugins", "Include installed plugins manifest in backup export"),
        backupSwitchTarget("settings.backup.export.include_local_scripts", "Embed locally imported .wlxplugin/.zip/.js packages inside backup JSON"),
        backupSwitchTarget("settings.backup.export.include_self_hosted_credentials", "Include plaintext endpoints and credentials for self-hosted multi-instance plugins in backup export", protectedFromMutation = true),
        backupTarget("settings.backup.export.confirm", "Confirm backup export selection and launch system file picker", AutomationTargetType.BUTTON, listOf(UiNavActions.CLICK)),
        backupTarget("settings.backup.export.close", "Dismiss backup export options sheet", AutomationTargetType.BUTTON, listOf(UiNavActions.CLICK)),
        backupTarget("settings.backup.restore.sheet", "Backup restore category selection sheet", AutomationTargetType.DIALOG, listOf(UiNavActions.SCROLL)),
        backupTarget("settings.backup.restore.toggle_all", "Select or deselect all backup restore categories", AutomationTargetType.BUTTON, listOf(UiNavActions.CLICK)),
        backupSwitchTarget("settings.backup.restore.section_appearance", "Include appearance and UI preferences in backup restore"),
        backupSwitchTarget("settings.backup.restore.section_audio", "Include audio, quality, and Hi-Fi settings in backup restore"),
        backupSwitchTarget("settings.backup.restore.section_servers", "Include music server configurations in backup restore"),
        backupSwitchTarget("settings.backup.restore.section_local_folders", "Include local library folder entries in backup restore"),
        backupSwitchTarget("settings.backup.restore.section_plugins", "Include plugins manifest in backup restore"),
        backupTarget("settings.backup.restore.cancel", "Cancel backup restore options sheet", AutomationTargetType.BUTTON, listOf(UiNavActions.CLICK)),
        backupTarget("settings.backup.restore.confirm", "Confirm backup restore selection", AutomationTargetType.BUTTON, listOf(UiNavActions.CLICK), protectedFromMutation = true),
        backupTarget("settings.backup.restore.close", "Dismiss backup restore options sheet", AutomationTargetType.BUTTON, listOf(UiNavActions.CLICK)),
    )

    override fun edges(): List<NavigationNodeEdge> =
        SettingsSubPage.entries
            .filter { it != SettingsSubPage.ROOT }
            .map { page ->
                NavigationNodeEdge(
                    nodeId = page.automationPageId,
                    parentId = page.parent?.automationPageId ?: "settings",
                    entryAction = UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE,
                    entryParams = mapOf("subPage" to page.subPageParam),
                )
            } + listOf(
            NavigationNodeEdge(nodeId = TARGET_LOCAL_SCANNER_INCREMENTAL_RESCAN, parentId = "settings.local_scanner", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_LOCAL_SCANNER_FULL_RESCAN, parentId = "settings.local_scanner", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = "settings.backup.export", parentId = "settings.backup", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = "settings.backup.import", parentId = "settings.backup", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = "settings.about.check_updates", parentId = "settings.about", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = "settings.about.include_prereleases", parentId = "settings.about", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_PLAY_PAUSE_FADE_ENABLED, parentId = "settings.personalization", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_THEME_MODE, parentId = "settings.appearance", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_ANIMATED_ARTWORK_ENABLED, parentId = "settings.appearance", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_ANIMATED_ARTWORK_WIFI_ONLY, parentId = "settings.appearance", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_ANIMATED_ARTWORK_EXTERNAL_ENABLED, parentId = "settings.appearance", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_ANIMATED_ARTWORK_EXTERNAL_URL, parentId = "settings.appearance", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_PLAY_PAUSE_FADE_DURATION_MS, parentId = "settings.personalization", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_PLAY_PAUSE_FADE_RESET, parentId = "settings.personalization", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_USB_EXCLUSIVE_TOGGLE, parentId = "settings.audio_output", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_USB_DEVICE_PICKER, parentId = "settings.audio_output", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_USB_RELEASE, parentId = "settings.audio_output", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_DSD_MODE, parentId = "settings.audio_output", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_PAUSE_ON_DIRECT_FAIL, parentId = "settings.audio_output", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_SCROBBLE_HISTORY_SYNC, parentId = "settings.playback_audio", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_ENCRYPTED_SEGMENT_CACHE_QUOTA, parentId = "settings.storage", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_ENCRYPTED_SEGMENT_CACHE_CLEAR, parentId = "settings.storage", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
            NavigationNodeEdge(nodeId = TARGET_ENCRYPTED_SEGMENT_CACHE_USAGE, parentId = "settings.storage", entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET),
        )

    private fun pageTarget(id: String, description: String, via: List<String> = emptyList()) =
        UiTargetDescriptor(
            id = id,
            category = "settings",
            description = description,
            supportedActions = listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = via,
            type = AutomationTargetType.PAGE.wireName,
        )

    private fun protectedAdbPageTarget(id: String, description: String, via: List<String>) =
        UiTargetDescriptor(
            id = id,
            category = "settings",
            description = description,
            supportedActions = emptyList(),
            supportedVia = via,
            protectedFromMutation = true,
            type = AutomationTargetType.PAGE.wireName,
        )

    private fun backupTarget(
        id: String,
        description: String,
        type: AutomationTargetType,
        actions: List<String>,
        protectedFromMutation: Boolean = false,
    ) = UiTargetDescriptor(
        id = id,
        category = "settings",
        description = description,
        supportedActions = actions,
        supportedVia = listOf("settings", "settings.backup"),
        protectedFromMutation = protectedFromMutation,
        type = type.wireName,
    )

    private fun backupSwitchTarget(
        id: String,
        description: String,
        protectedFromMutation: Boolean = false,
    ) = backupTarget(
        id = id,
        description = description,
        type = AutomationTargetType.SWITCH,
        actions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK),
        protectedFromMutation = protectedFromMutation,
    )

    companion object {
        const val TARGET_LOCAL_SCANNER_INCREMENTAL_RESCAN: String = "settings.local_scanner.incremental_rescan"
        const val TARGET_LOCAL_SCANNER_FULL_RESCAN: String = "settings.local_scanner.full_rescan"
        const val TARGET_THEME_MODE: String = "settings.appearance.theme_mode"
        const val TARGET_USB_EXCLUSIVE_TOGGLE: String = "settings.audio_output.usb_exclusive_toggle"
        const val TARGET_USB_DEVICE_PICKER: String = "settings.audio_output.usb_device_picker"
        const val TARGET_USB_RELEASE: String = "settings.audio_output.usb_release"
        const val TARGET_DSD_MODE: String = "settings.audio_output.dsd_mode"
        const val TARGET_PAUSE_ON_DIRECT_FAIL: String = "settings.audio_output.pause_on_direct_fail"
        const val TARGET_ENCRYPTED_SEGMENT_CACHE_QUOTA: String = "settings.storage.encrypted_segment_cache_quota"
        const val TARGET_ENCRYPTED_SEGMENT_CACHE_CLEAR: String = "settings.storage.encrypted_segment_cache_clear"
        const val TARGET_ENCRYPTED_SEGMENT_CACHE_USAGE: String = "settings.storage.encrypted_segment_cache_usage"
    }
}
