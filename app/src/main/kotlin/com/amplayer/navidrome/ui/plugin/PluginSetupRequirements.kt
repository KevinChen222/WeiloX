package com.amplayer.navidrome.ui.plugin

import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginVariableType

/**
 * Outcome delivered after confirming a plugin import so Onboarding and Source Management can
 * route multi-instance plugins into instance creation and mandatory-config plugins into setup
 * BEFORE activating and navigating away.
 */
data class PluginImportOutcome(
    val plugin: InstalledPlugin,
    val multiInstancePackage: InstalledPluginPackage? = null,
    val requiresSetup: Boolean = false,
    val preferredSetupTab: PluginAuthTab? = null,
)

internal fun PluginAuthSpec.hasEndpointListVariable(): Boolean =
    userVariables.any { it.effectiveType == PluginVariableType.ENDPOINT_LIST }

internal fun InstalledPlugin.hasEndpointListVariable(): Boolean =
    authSpec.hasEndpointListVariable()

/**
 * Returns `true` when the plugin requires explicit user variable configuration (such as a
 * self-hosted server `ENDPOINT_LIST` or credentials-only parameters) before it can serve content.
 */
internal fun InstalledPlugin.requiresConfiguration(): Boolean =
    authSpec.hasEndpointListVariable() ||
        (authSpec.hasUserVariables && !authSpec.hasQrAuth && !authSpec.hasWebAuth)

/**
 * Returns `true` when a newly imported primary plugin must complete setup (or multi-instance
 * creation) before being activated as the active source and leaving Onboarding.
 */
internal fun InstalledPlugin.requiresMandatorySetupBeforeActivation(): Boolean =
    !authState.loggedIn && (supportsMultiInstance || requiresConfiguration())

internal fun PluginPreviewInfo.requiresInteractiveSetupBeforeActivation(): Boolean =
    supportsMultiInstance ||
        authSpec.hasEndpointListVariable() ||
        (authSpec.hasUserVariables && !authSpec.hasQrAuth && !authSpec.hasWebAuth)

internal fun InstalledPlugin.preferredSetupTab(): PluginAuthTab? = when {
    requiresConfiguration() -> PluginAuthTab.VARIABLES
    authSpec.hasQrAuth -> PluginAuthTab.QR
    authSpec.hasWebAuth -> PluginAuthTab.WEB
    authSpec.hasUserVariables -> PluginAuthTab.VARIABLES
    else -> null
}

internal fun buildFallbackMultiInstancePackage(
    installed: InstalledPlugin,
    preview: PluginPreviewInfo,
): InstalledPluginPackage = InstalledPluginPackage(
    packageId = installed.packageId,
    name = preview.name,
    author = preview.author,
    version = preview.version,
    description = preview.description,
    srcUrl = preview.srcUrl,
    kind = preview.kind,
    supportsMultiInstance = true,
    packageFormat = preview.packageFormat,
    packageFileCount = preview.packageFileCount,
    capabilities = preview.capabilities,
    authSpec = preview.authSpec,
)
