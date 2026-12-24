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
