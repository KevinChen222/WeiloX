package com.amplayer.navidrome.ui.settings

import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiTargetDescriptor
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.NavigationNodeContributor
import com.amplayer.navidrome.core.automation.registry.NavigationNodeEdge
import com.amplayer.navidrome.core.automation.registry.TargetCatalogContributor
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Domain automation contributor for Settings surfaces and reusable controls.
 */
@Singleton
class SettingsAutomationContributor @Inject constructor() :
    TargetCatalogContributor,
    NavigationNodeContributor {

    override val contributorId: String = "settings"

    override fun targets(): List<UiTargetDescriptor> = listOf(
        UiTargetDescriptor(
            id = "settings",
            category = "settings",
            description = "Settings root screen",
            supportedActions = listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            type = AutomationTargetType.PAGE.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.personalization",
            category = "settings",
            description = "Settings personalization subpage",
            supportedActions = listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.PAGE.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.gestures.predictive_back",
            category = "settings",
            description = "Predictive back gesture toggle inside personalization settings",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.personalization"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.personalization.artist_page_style",
            category = "settings",
            description = "Artist page layout style selector (iOS 26 / iOS 27) inside personalization settings",
            supportedActions = listOf("read", UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings", "settings.personalization"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.hifi_dsp",
            category = "settings",
            description = "Hi-Fi audio and DSP settings subpage",
            supportedActions = listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.PAGE.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.adb_test_session",
            category = "settings",
            description = "ADB Test Session read-only status screen",
            supportedActions = emptyList(),
            supportedVia = listOf("settings"),
            protectedFromMutation = true,
            type = AutomationTargetType.PAGE.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.export",
            category = "settings",
            description = "Open Backup v6 export options sheet",
            supportedActions = listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.import",
            category = "settings",
            description = "Open backup file picker to restore settings/plugins",
            supportedActions = listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("settings"),
            protectedFromMutation = true,
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.export.sheet",
            category = "settings",
            description = "Backup export category selection sheet",
            supportedActions = listOf(UiNavActions.SCROLL),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.DIALOG.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.export.toggle_all",
            category = "settings",
            description = "Select or deselect all backup export categories",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.export.section_appearance",
            category = "settings",
            description = "Include appearance and UI preferences in backup export",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.export.section_audio",
            category = "settings",
            description = "Include audio, quality, and Hi-Fi settings in backup export",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.export.section_servers",
            category = "settings",
            description = "Include legacy music server configurations in backup export",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.export.section_local_folders",
            category = "settings",
            description = "Include local library folder entries in backup export",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.export.section_plugins",
            category = "settings",
            description = "Include installed plugins manifest in backup export",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.export.include_local_scripts",
            category = "settings",
            description = "Embed locally imported .wlxplugin/.zip/.js packages inside backup JSON",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.export.include_self_hosted_credentials",
            category = "settings",
            description = "Include plaintext endpoints and credentials for self-hosted multi-instance plugins in backup export",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.export.section_listening",
            category = "settings",
            description = "Include listening profile and dislikes in backup export",
            supportedActions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.SWITCH.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.export.confirm",
            category = "settings",
            description = "Confirm backup export selection and launch system file picker",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.export.close",
            category = "settings",
            description = "Dismiss backup export options sheet",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.restore.sheet",
            category = "settings",
            description = "Backup restore category selection sheet",
            supportedActions = listOf(UiNavActions.SCROLL),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.DIALOG.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.restore.confirm",
            category = "settings",
            description = "Confirm backup restore selection",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("settings"),
            protectedFromMutation = true,
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "settings.backup.restore.close",
            category = "settings",
            description = "Dismiss backup restore options sheet",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("settings"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
    )

    override fun edges(): List<NavigationNodeEdge> = listOf(
        NavigationNodeEdge(
            nodeId = "settings.personalization",
            parentId = "settings",
            entryAction = UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE,
            entryParams = mapOf("subPage" to "personalization"),
        ),
        NavigationNodeEdge(
            nodeId = "settings.hifi_dsp",
            parentId = "settings",
            entryAction = UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE,
            entryParams = mapOf("subPage" to "hifi_dsp"),
        ),
        NavigationNodeEdge(
            nodeId = "settings.adb_test_session",
            parentId = "settings",
            entryAction = UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE,
            entryParams = mapOf("subPage" to "adb_test_session"),
        ),
    )
}
