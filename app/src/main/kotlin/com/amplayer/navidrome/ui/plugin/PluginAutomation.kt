package com.amplayer.navidrome.ui.plugin

import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiTargetDescriptor
import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.NavigationNodeContributor
import com.amplayer.navidrome.core.automation.registry.NavigationNodeEdge
import com.amplayer.navidrome.core.automation.registry.TargetCatalogContributor
import com.amplayer.navidrome.core.automation.spi.UiSourceKind
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Domain automation contributor for plugin library sections, items, and plugin detail pages.
 */
@Singleton
class PluginAutomationContributor @Inject constructor() :
    TargetCatalogContributor,
    NavigationNodeContributor {

    override val contributorId: String = "plugin"

    override fun targets(): List<UiTargetDescriptor> = listOf(
        UiTargetDescriptor(
            id = "plugin.library.section",
            category = "plugin",
            description = "Plugin-provided library section",
            params = listOf(
                UiTargetParamSpec("sectionId", "string", description = "Plugin section ID"),
                UiTargetParamSpec("title", "string", description = "Section title"),
                UiTargetParamSpec("index", "int"),
            ),
            supportedActions = listOf(UiNavActions.SCROLL),
            requiresLogin = true,
            type = AutomationTargetType.SECTION.wireName,
        ),
        UiTargetDescriptor(
            id = "plugin.library.section.item",
            category = "plugin",
            description = "Item inside a plugin library section",
            supportedActions = listOf(UiNavActions.CLICK, UiNavActions.LONG_CLICK, UiNavActions.SCROLL),
            requiresLogin = true,
            type = AutomationTargetType.ALBUM_CARD.wireName,
        ),
        UiTargetDescriptor(
            id = "plugin.library.section.item.more",
            category = "plugin",
            description = "More context menu trigger for a plugin library section item",
            supportedActions = listOf(UiNavActions.CLICK),
            requiresLogin = true,
            type = AutomationTargetType.BUTTON.wireName,
        ),
    )

    override fun edges(): List<NavigationNodeEdge> = listOf(
        NavigationNodeEdge(
            nodeId = "plugin.library.section",
            parentId = "library",
            entryAction = UiNavigationPlanner.STEP_SCROLL_TO_SECTION,
            requiredSourceKinds = setOf(UiSourceKind.PLUGIN),
            requiresLogin = true,
        ),
        NavigationNodeEdge(
            nodeId = "servers.plugin.detail",
            parentId = "servers",
            entryAction = UiNavigationPlanner.STEP_OPEN_PLUGIN_DETAIL,
            requiredParams = listOf("pluginId"),
        ),
    )
}
