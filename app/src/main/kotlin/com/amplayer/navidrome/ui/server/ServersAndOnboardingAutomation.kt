package com.amplayer.navidrome.ui.server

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
 * Domain automation contributor covering Local-First Onboarding, Server Management,
 * Multi-Instance plugin lifecycle, native ENDPOINT_LIST editing, Shares, Quick Switcher,
 * Local Folder management, and Plugin Auth (QR / WebView / Variables).
 */
@Singleton
class ServersAndOnboardingAutomationContributor @Inject constructor() :
    TargetCatalogContributor,
    NavigationNodeContributor {

    override val contributorId: String = "servers_and_onboarding"

    private fun target(
        id: String,
        category: String,
        desc: String,
        params: List<UiTargetParamSpec> = emptyList(),
        actions: List<String> = listOf(UiNavActions.CLICK),
        via: List<String> = emptyList(),
        protectedFromMutation: Boolean = false,
        type: AutomationTargetType = AutomationTargetType.BUTTON,
    ): UiTargetDescriptor = UiTargetDescriptor(
        id = id,
        category = category,
        description = desc,
        params = params,
        supportedActions = actions,
        supportedVia = via,
        protectedFromMutation = protectedFromMutation,
        type = type.wireName,
    )

    override fun targets(): List<UiTargetDescriptor> = listOf(
        // Local-First Onboarding
        target("onboarding.root", "onboarding", "Local-First onboarding root screen", actions = listOf(UiNavActions.SCROLL), type = AutomationTargetType.SECTION),
        target("onboarding.hub", "onboarding", "Onboarding hub list", actions = listOf(UiNavActions.SCROLL), type = AutomationTargetType.SECTION),
        target("onboarding.open_settings", "onboarding", "Open Settings from onboarding to change language, theme, or ADB Test Session"),
        target("onboarding.local_folder", "onboarding", "Primary CTA to add a local music folder"),
        target("onboarding.import_plugin", "onboarding", "Secondary CTA to open plugin import"),
        target(
            "onboarding.add_plugin_instance",
            "onboarding",
            "Create a new instance of an installed multi-instance plugin package from onboarding",
            params = listOf(UiTargetParamSpec("entryId", "string", description = "Plugin package ID")),
        ),
        target("onboarding.restore_backup", "onboarding", "Restore library from backup archive"),
        target(
            "onboarding.saved_source",
            "onboarding",
            "Select an already-saved source from onboarding",
            params = listOf(UiTargetParamSpec("entryId", "string", description = "Saved ServerId")),
        ),
        target("onboarding.licenses", "onboarding", "Open open-source licenses from onboarding"),
        target("onboarding.plugin_import", "onboarding", "Onboarding plugin import step", actions = listOf(UiNavActions.SCROLL), type = AutomationTargetType.SECTION),
        target("onboarding.plugin_import.file", "onboarding", "Import local plugin file during onboarding", via = listOf("onboarding.plugin_import")),
        target("onboarding.plugin_import.url", "onboarding", "Import plugin from URL during onboarding", via = listOf("onboarding.plugin_import")),

        // Server Management & Legacy Migration
        target("servers.manage.list", "servers", "Server and audio source management list", actions = listOf(UiNavActions.SCROLL), via = listOf("servers"), type = AutomationTargetType.SECTION),
        target("servers.manage.add_source", "servers", "Open Add Source chooser menu", via = listOf("servers")),
        target(
            "servers.manage.source_row",
            "servers",
            "Open source detail screen for a configured source",
            params = listOf(UiTargetParamSpec("entryId", "string", description = "ServerId")),
            via = listOf("servers"),
        ),
        target(
            "servers.manage.switch_source",
            "servers",
            "Switch active source to an inactive configured source",
            params = listOf(
                UiTargetParamSpec("entryId", "string", description = "ServerId"),
                UiTargetParamSpec("serverId", "string", description = "ServerId alias"),
                UiTargetParamSpec("title", "string", description = "Source display name"),
                UiTargetParamSpec("index", "int", description = "0-based index in inactive sources"),
            ),
            via = listOf("servers"),
        ),
        target("servers.manage.shares", "servers", "Open remote public shares sheet", via = listOf("servers")),
        target("servers.legacy_migration.banner", "servers", "Non-destructive legacy server migration banner", actions = emptyList(), type = AutomationTargetType.SECTION),
        target("servers.legacy_migration.action", "servers", "Trigger lossless legacy server migration or plugin import", protectedFromMutation = true),
        target("servers.legacy_upgrade.banner", "servers", "Architecture upgrade notice for retired legacy built-in Subsonic servers", actions = emptyList(), type = AutomationTargetType.SECTION),
        target("servers.legacy_upgrade.backup", "servers", "Open Settings to export backup before clean reinstall"),
        target("servers.legacy_upgrade.clear", "servers", "Clear retired legacy built-in Subsonic server entries", protectedFromMutation = true),
        target("home.plugin.configure", "home", "Configure unconfigured plugin server endpoints or sign in from Home empty/error state", via = listOf("home")),

        // Add Source Chooser & Screen
        target("servers.add_chooser.panel", "servers", "Add Source anchored chooser panel", actions = emptyList(), type = AutomationTargetType.DIALOG),
        target("servers.add_chooser.local_folder", "servers", "Add local music folder from chooser"),
        target(
            "servers.add_chooser.plugin_instance",
            "servers",
            "Create a new multi-instance plugin server from chooser",
            params = listOf(UiTargetParamSpec("entryId", "string", description = "Plugin package ID")),
        ),
        target("servers.add_chooser.plugin_file", "servers", "Import plugin package/script file from chooser"),
        target("servers.add_chooser.plugin_url", "servers", "Import plugin from URL via chooser"),
        target("servers.add_chooser.backup", "servers", "Import backup archive from chooser"),
        target("servers.add.screen", "servers", "Local-First add source or legacy server screen", actions = listOf(UiNavActions.SCROLL), via = listOf("servers"), type = AutomationTargetType.SECTION),
        target("servers.add.local_folder", "servers", "Add local folder from add-source screen", via = listOf("servers")),
        target(
            "servers.add.plugin_instance",
            "servers",
            "Create multi-instance plugin server from add-source screen",
            params = listOf(UiTargetParamSpec("entryId", "string", description = "Plugin package ID")),
            via = listOf("servers"),
        ),
        target("servers.add.import_plugin_file", "servers", "Import plugin file from add-source screen", via = listOf("servers")),
        target("servers.add.import_plugin_url", "servers", "Import plugin URL from add-source screen", via = listOf("servers")),
        target("servers.legacy.delete", "servers", "Remove legacy server", protectedFromMutation = true),
        target("servers.confirm_delete.dialog", "servers", "Destructive server removal confirmation dialog", actions = emptyList(), protectedFromMutation = true, type = AutomationTargetType.DIALOG),

        // Quick Source Switcher
        target("servers.quick_switcher.trigger", "servers", "Top-bar source switcher pill"),
        target("servers.quick_switcher.panel", "servers", "Quick source switcher popover", actions = listOf(UiNavActions.SCROLL), type = AutomationTargetType.DIALOG),
        target(
            "servers.quick_switcher.item",
            "servers",
            "Selectable audio source item inside quick source switcher",
            params = listOf(
                UiTargetParamSpec("entryId", "string", description = "ServerId or quick action key"),
                UiTargetParamSpec("serverId", "string", description = "ServerId alias"),
                UiTargetParamSpec("title", "string", description = "Displayed source title"),
            ),
            via = listOf("servers.quick_switcher.panel"),
        ),
        target("servers.quick_switcher.manage", "servers", "Open Source Management from quick source switcher"),

        // Local Folder Detail & Manager
        target("servers.local.detail.screen", "servers", "Local source detail screen", actions = listOf(UiNavActions.SCROLL), via = listOf("servers"), type = AutomationTargetType.SECTION),
        target("servers.local.detail.activate", "servers", "Activate local source", via = listOf("servers")),
        target("servers.local.detail.reset", "servers", "Reset all local folders", protectedFromMutation = true),
        target("servers.local.folders.card", "servers", "Configured local folders manager card", actions = emptyList(), type = AutomationTargetType.SECTION),
        target("servers.local.folders.add", "servers", "Add local music folder directory"),
        target("servers.local.folders.rescan", "servers", "Trigger incremental local folder rescan"),
        target("servers.local.folders.full_rescan", "servers", "Trigger full local folder rescan rebuilding all metadata"),

        // Remote Shares Sheet
        target("servers.shares.sheet", "servers", "Public shares management sheet", actions = listOf(UiNavActions.SCROLL), via = listOf("servers"), type = AutomationTargetType.DIALOG),
        target("servers.shares.refresh", "servers", "Refresh remote shares list", via = listOf("servers")),
        target("servers.shares.item", "servers", "Single share record card", params = listOf(UiTargetParamSpec("entryId", "string")), actions = emptyList(), type = AutomationTargetType.SECTION),
        target("servers.shares.copy", "servers", "Copy public share link", params = listOf(UiTargetParamSpec("entryId", "string"))),
        target("servers.shares.send", "servers", "Share public link via system chooser", params = listOf(UiTargetParamSpec("entryId", "string"))),
        target("servers.shares.delete", "servers", "Delete remote public share", params = listOf(UiTargetParamSpec("entryId", "string")), protectedFromMutation = true),

        // Endpoints Editor & Plugin Variables
        target("servers.endpoints.section", "servers", "Multi-endpoint routing configuration section", actions = listOf(UiNavActions.SCROLL), type = AutomationTargetType.SECTION),
        target("servers.endpoints.route_mode", "servers", "Endpoint route mode selector (AUTO / PREFER_PINNED / LOCK_PINNED)"),
        target("servers.endpoints.add", "servers", "Add a new connection endpoint"),

        // Multi-Instance Plugin Section, Detail, Import & Protected Auth Surfaces
        target("servers.plugin.section", "plugin", "Installed plugins and multi-instance packages section", actions = listOf(UiNavActions.SCROLL), via = listOf("servers"), type = AutomationTargetType.SECTION),
        target("servers.plugin.check_updates", "plugin", "Check URL-installed plugins for updates", via = listOf("servers")),
        target("servers.plugin.import_file", "plugin", "Import plugin from file", via = listOf("servers")),
        target("servers.plugin.import_url", "plugin", "Import plugin from URL", via = listOf("servers")),
        target(
            "servers.plugin.add_instance",
            "plugin",
            "Add a new instance for a multi-instance plugin package",
            params = listOf(UiTargetParamSpec("entryId", "string", description = "Plugin package ID")),
            via = listOf("servers"),
        ),
        target(
            "servers.plugin.item",
            "plugin",
            "Open installed plugin or instance detail screen",
            params = listOf(UiTargetParamSpec("entryId", "string", description = "Plugin scopeKey")),
            via = listOf("servers"),
        ),
        target("servers.plugin.instance_create.dialog", "plugin", "Create multi-instance server dialog", actions = emptyList(), type = AutomationTargetType.DIALOG),
        target("servers.plugin.instance_create.name", "plugin", "Instance display name input", actions = listOf(UiNavActions.CLICK, UiNavActions.INPUT_TEXT)),
        target("servers.plugin.import_url.dialog", "plugin", "Import plugin from URL dialog", actions = emptyList(), type = AutomationTargetType.DIALOG),
        target("servers.plugin.import_url.field", "plugin", "Plugin URL text input", actions = listOf(UiNavActions.CLICK, UiNavActions.INPUT_TEXT)),
        target("servers.plugin.import_confirm.dialog", "plugin", "Plugin import clean-room confirmation dialog", actions = emptyList(), protectedFromMutation = true, type = AutomationTargetType.DIALOG),
        target("servers.plugin.detail.screen", "plugin", "Installed plugin detail screen", actions = listOf(UiNavActions.SCROLL), via = listOf("servers.plugin.detail"), type = AutomationTargetType.SECTION),
        target("servers.plugin.detail.activate", "plugin", "Switch active source to this plugin instance", via = listOf("servers.plugin.detail")),
        target("servers.plugin.detail.auth", "plugin", "Open plugin account authentication sheet", via = listOf("servers.plugin.detail"), protectedFromMutation = true),
        target("servers.plugin.detail.variables", "plugin", "Open plugin parameters and endpoints editor", via = listOf("servers.plugin.detail")),
        target("servers.plugin.detail.rename_instance", "plugin", "Rename this multi-instance plugin server", via = listOf("servers.plugin.detail")),
        target("servers.plugin.detail.rename_dialog", "plugin", "Rename instance dialog", actions = emptyList(), type = AutomationTargetType.DIALOG),
        target("servers.plugin.detail.rename_field", "plugin", "Rename instance input field", actions = listOf(UiNavActions.CLICK, UiNavActions.INPUT_TEXT)),
        target("servers.plugin.detail.enabled", "plugin", "Enable or disable plugin instance", via = listOf("servers.plugin.detail")),
        target(
            "servers.plugin.detail.scrobble_sync",
            "plugin",
            "Toggle listening history sync (scrobble) for this plugin instance",
            actions = AutomationTargetType.SWITCH.defaultActions + listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            via = listOf("servers.plugin.detail"),
            type = AutomationTargetType.SWITCH,
        ),
        target(
            "servers.plugin.detail.scrobble_status",
            "plugin",
            "Read-only listening history sync pending count and last failure status for this plugin instance",
            actions = listOf("read"),
            via = listOf("servers.plugin.detail"),
            type = AutomationTargetType.CUSTOM,
        ),
        target("servers.plugin.detail.share_logs", "plugin", "Share redacted plugin diagnostic logs", via = listOf("servers.plugin.detail")),
        target("servers.plugin.detail.export_logs", "plugin", "Export redacted plugin diagnostic logs to file", via = listOf("servers.plugin.detail")),
        target("servers.plugin.detail.clear_logs", "plugin", "Clear plugin diagnostic logs", via = listOf("servers.plugin.detail")),
        target("servers.plugin.detail.delete_instance", "plugin", "Delete only this plugin instance", via = listOf("servers.plugin.detail"), protectedFromMutation = true),
        target("servers.plugin.detail.uninstall", "plugin", "Uninstall plugin or entire multi-instance package", via = listOf("servers.plugin.detail"), protectedFromMutation = true),
        target("servers.plugin.auth.sheet", "plugin", "Plugin authentication and configuration sheet", actions = emptyList(), protectedFromMutation = true, type = AutomationTargetType.DIALOG),
        target("servers.plugin.auth.close", "plugin", "Close plugin auth sheet"),
        target("servers.plugin.auth.done", "plugin", "Dismiss plugin auth sheet"),
        target("servers.plugin.auth.mode_tabs", "plugin", "Switch plugin auth mode tab", protectedFromMutation = true),
        target("servers.plugin.auth.qr.pane", "plugin", "QR code login pane", actions = listOf(UiNavActions.SCROLL), protectedFromMutation = true, type = AutomationTargetType.SECTION),
        target("servers.plugin.auth.qr.save", "plugin", "Save login QR code", protectedFromMutation = true),
        target("servers.plugin.auth.qr.refresh", "plugin", "Refresh login QR code", protectedFromMutation = true),
        target("servers.plugin.auth.web.pane", "plugin", "Isolated WebView login pane", actions = emptyList(), protectedFromMutation = true, type = AutomationTargetType.SECTION),
        target("servers.plugin.auth.web.capture", "plugin", "Capture WebView session cookies", protectedFromMutation = true),
        target("servers.plugin.variables.pane", "plugin", "Plugin user variables configuration pane", actions = listOf(UiNavActions.SCROLL), type = AutomationTargetType.SECTION),
        target("servers.plugin.variables.endpoints", "plugin", "Native ENDPOINT_LIST multi-endpoint variable editor", params = listOf(UiTargetParamSpec("entryId", "string")), actions = listOf(UiNavActions.SCROLL), type = AutomationTargetType.SECTION),
        target("servers.plugin.variables.toggle", "plugin", "Boolean plugin variable switch", params = listOf(UiTargetParamSpec("entryId", "string"))),
        target("servers.plugin.variables.field", "plugin", "Text plugin variable input", params = listOf(UiTargetParamSpec("entryId", "string")), actions = listOf(UiNavActions.CLICK, UiNavActions.INPUT_TEXT)),
        target("servers.plugin.variables.secret_field", "plugin", "Sensitive password/token plugin variable input", params = listOf(UiTargetParamSpec("entryId", "string")), actions = emptyList(), protectedFromMutation = true),
        target("servers.plugin.variables.save", "plugin", "Save plugin variables", protectedFromMutation = true),
        target("servers.plugin.variables.clear", "plugin", "Clear plugin variables", protectedFromMutation = true),
    )

    override fun edges(): List<NavigationNodeEdge> = listOf(
        NavigationNodeEdge(
            nodeId = "servers.manage.list",
            parentId = "servers",
            entryAction = UiNavigationPlanner.STEP_OPEN_SERVERS,
        ),
        NavigationNodeEdge(
            nodeId = "servers.shares.sheet",
            parentId = "servers",
            entryAction = UiNavigationPlanner.STEP_OPEN_SHARES,
        ),
        NavigationNodeEdge(
            nodeId = "servers.plugin.detail.screen",
            parentId = "servers.plugin.detail",
            entryAction = UiNavigationPlanner.STEP_OPEN_PLUGIN_DETAIL,
        ),
    )
}
