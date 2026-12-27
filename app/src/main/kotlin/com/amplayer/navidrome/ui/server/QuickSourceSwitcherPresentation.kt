package com.amplayer.navidrome.ui.server

import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.ui.plugin.hasEndpointListVariable
import com.amplayer.navidrome.ui.plugin.requiresConfiguration
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.mochiMenuTarget

internal enum class PluginReadiness {
    READY,
    NEEDS_AUTH,
    UNCONFIGURED,
    DISABLED,
}

@Immutable
internal data class PluginEndpointDisplayInfo(
    val hasConfiguredEndpoints: Boolean,
    val activeEndpointLabel: String? = null,
)

@Immutable
internal data class QuickSwitcherPluginPartition(
    val selfHostedMultiInstance: List<ServerConfig>,
    val otherPlugins: List<ServerConfig>,
)

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface OptionalPluginManagerEntryPoint {
    fun optionalPluginManager(): Optional<PluginManager>
}

@Composable
internal fun rememberOptionalPluginManager(): PluginManager? {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                OptionalPluginManagerEntryPoint::class.java,
            ).optionalPluginManager().orElse(null)
        }.getOrNull()
    }
}

/**
 * Best-effort initial SAF document URI pointing at the user's primary `Music` folder on API 26+
 * so the system tree picker avoids landing in restricted `Download` / storage root directories.
 */
internal fun buildDefaultMusicFolderInitialUri(): Uri? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        runCatching {
            DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:Music",
            )
        }.getOrNull()
    } else {
        null
    }

internal fun resolvePluginReadiness(
    pluginMeta: InstalledPlugin?,
    hasConfiguredEndpoints: Boolean? = null,
): PluginReadiness {
    if (pluginMeta == null) return PluginReadiness.UNCONFIGURED
    if (!pluginMeta.enabled) return PluginReadiness.DISABLED
    if (pluginMeta.hasEndpointListVariable()) {
        if (hasConfiguredEndpoints == false) return PluginReadiness.UNCONFIGURED
        if (pluginMeta.authState.loggedIn) return PluginReadiness.READY
        return if (hasConfiguredEndpoints == true) {
            PluginReadiness.NEEDS_AUTH
        } else {
            PluginReadiness.UNCONFIGURED
        }
    }
    if (pluginMeta.requiresConfiguration()) {
        return if (pluginMeta.authState.loggedIn) {
            PluginReadiness.READY
        } else {
            PluginReadiness.UNCONFIGURED
        }
    }
    if (pluginMeta.authSpec.hasAnyAuthMethod) {
        return if (pluginMeta.authState.loggedIn) {
            PluginReadiness.READY
        } else {
            PluginReadiness.NEEDS_AUTH
        }
    }
    return PluginReadiness.READY
}

/**
 * Derives a truthful health indicator tone for plugin sources. Unconfigured or logged-out plugins
 * that declare required variables/endpoints or authentication NEVER report [ServerHealthTone.HEALTHY].
 */
internal fun resolvePluginHealthTone(
    pluginMeta: InstalledPlugin?,
    hasConfiguredEndpoints: Boolean? = null,
): ServerHealthTone = when (resolvePluginReadiness(pluginMeta, hasConfiguredEndpoints)) {
    PluginReadiness.READY -> ServerHealthTone.HEALTHY
    PluginReadiness.NEEDS_AUTH -> {
        if (pluginMeta?.hasEndpointListVariable() == true && hasConfiguredEndpoints == true) {
            ServerHealthTone.WARNING
        } else {
            ServerHealthTone.NEUTRAL
        }
    }
    PluginReadiness.UNCONFIGURED,
    PluginReadiness.DISABLED,
    -> ServerHealthTone.NEUTRAL
}

internal fun resolveActiveSourcePillTitle(
    activeServer: ServerConfig,
    pluginMeta: InstalledPlugin?,
    fallbackDisplayName: String,
): String = if (activeServer.isPlugin) {
    pluginMeta?.name?.trim()?.takeIf { it.isNotEmpty() }
        ?: activeServer.name.trim().ifEmpty { fallbackDisplayName }
} else {
    fallbackDisplayName
}

internal fun extractEndpointDisplayInfo(
    plugin: InstalledPlugin,
    userVariables: Map<String, String>,
): PluginEndpointDisplayInfo {
    val endpointSpec = plugin.authSpec.userVariables
        .firstOrNull { it.effectiveType == PluginVariableType.ENDPOINT_LIST }
        ?: return PluginEndpointDisplayInfo(hasConfiguredEndpoints = false, activeEndpointLabel = null)
    val decoded = PluginEndpointListCodec.decodeOrNull(userVariables[endpointSpec.key])
        ?: return PluginEndpointDisplayInfo(hasConfiguredEndpoints = false, activeEndpointLabel = null)
    val enabled = decoded.endpoints.filter { it.enabled && it.url.isNotBlank() }
    val candidates = enabled.ifEmpty { decoded.endpoints.filter { it.url.isNotBlank() } }
    if (candidates.isEmpty()) {
        return PluginEndpointDisplayInfo(hasConfiguredEndpoints = false, activeEndpointLabel = null)
    }
    val chosen = decoded.preferredEndpointId?.let { prefId ->
        candidates.firstOrNull { it.id == prefId }
    } ?: candidates.first()
    val hostOrLabel = chosen.effectiveLabel.trim()
        .ifEmpty { extractReadableHost(chosen.url) }
        .takeIf { it.isNotBlank() }
    return PluginEndpointDisplayInfo(
        hasConfiguredEndpoints = true,
        activeEndpointLabel = hostOrLabel,
    )
}

/**
 * Identifies auto-created blank `inst_*` placeholder instances that share the package's default
 * name, lack credentials/endpoints, and have at least one configured sibling for the same package.
 */
internal fun isGhostUnconfiguredPluginInstance(
    plugin: InstalledPlugin,
    allPlugins: List<InstalledPlugin>,
    packageDefaultName: String?,
    endpointInfoByPluginId: Map<String, PluginEndpointDisplayInfo> = emptyMap(),
): Boolean {
    val instId = plugin.instanceId ?: return false
    if (!instId.startsWith("inst_")) return false
    if (plugin.authState.loggedIn) return false
    if (endpointInfoByPluginId[plugin.pluginId]?.hasConfiguredEndpoints == true) return false
    val defaultName = packageDefaultName?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    if (!plugin.name.trim().equals(defaultName, ignoreCase = true)) return false
    return allPlugins.any { sibling ->
        sibling.packageId == plugin.packageId &&
            sibling.pluginId != plugin.pluginId &&
            (
                sibling.authState.loggedIn ||
                    endpointInfoByPluginId[sibling.pluginId]?.hasConfiguredEndpoints == true ||
                    sibling.instanceId?.startsWith("inst_") != true
                )
    }
}

internal fun partitionQuickSwitcherPlugins(
    pluginServers: List<ServerConfig>,
    activeServerId: ServerId?,
    pluginsByServerId: Map<ServerId, InstalledPlugin>,
    packageNamesById: Map<String, String> = emptyMap(),
    endpointInfoByPluginId: Map<String, PluginEndpointDisplayInfo> = emptyMap(),
): QuickSwitcherPluginPartition {
    val allInstalled = pluginsByServerId.values.toList()
    val visiblePlugins = pluginServers.filter { server ->
        if (server.id == activeServerId) return@filter true
        val meta = pluginsByServerId[server.id] ?: return@filter true
        val pkgName = packageNamesById[meta.packageId]
        !isGhostUnconfiguredPluginInstance(
            plugin = meta,
            allPlugins = allInstalled,
            packageDefaultName = pkgName,
            endpointInfoByPluginId = endpointInfoByPluginId,
        )
    }
    val selfHosted = ArrayList<ServerConfig>()
    val others = ArrayList<ServerConfig>()
    for (server in visiblePlugins) {
        val meta = pluginsByServerId[server.id]
        val isMulti = meta?.isMultiInstance == true ||
            server.id.pluginIdOrNull?.contains(ServerId.INSTANCE_SEPARATOR) == true
        if (isMulti) {
            selfHosted += server
        } else {
            others += server
        }
    }
    return QuickSwitcherPluginPartition(
        selfHostedMultiInstance = selfHosted,
        otherPlugins = others,
    )
}

internal fun formatMultiInstanceQuickSwitcherSubtitle(
    instanceName: String,
    packageName: String?,
    endpointInfo: PluginEndpointDisplayInfo?,
    pluginMeta: InstalledPlugin?,
    signedInLabel: String,
    notConfiguredLabel: String,
    notSignedInLabel: String,
    pluginFallbackLabel: String,
): String {
    val pkgLabel = packageName?.trim()?.takeIf {
        it.isNotEmpty() && !it.equals(instanceName.trim(), ignoreCase = true)
    }
    val signedInUser = pluginMeta?.authState
        ?.takeIf { it.loggedIn }
        ?.account?.nickname?.trim()?.takeIf { it.isNotEmpty() }
    val activeHost = endpointInfo?.activeEndpointLabel?.trim()?.takeIf { it.isNotEmpty() }
    val readiness = resolvePluginReadiness(pluginMeta, endpointInfo?.hasConfiguredEndpoints)
    val detail = when {
        activeHost != null && readiness == PluginReadiness.NEEDS_AUTH -> "$activeHost · $notSignedInLabel"
        activeHost != null -> activeHost
        signedInUser != null -> signedInUser
        readiness == PluginReadiness.READY && pluginMeta?.authState?.loggedIn == true -> signedInLabel
        readiness == PluginReadiness.UNCONFIGURED -> notConfiguredLabel
        readiness == PluginReadiness.NEEDS_AUTH -> notSignedInLabel
        else -> pluginFallbackLabel
    }
    return if (pkgLabel != null) "$pkgLabel · $detail" else detail
}

internal fun formatSinglePluginQuickSwitcherSubtitle(
    pluginMeta: InstalledPlugin?,
    endpointInfo: PluginEndpointDisplayInfo?,
    signedInAs: (String) -> String,
    signedInLabel: String,
    notConfiguredLabel: String,
    notSignedInLabel: String,
    pluginFallbackLabel: String,
): String {
    val readiness = resolvePluginReadiness(pluginMeta, endpointInfo?.hasConfiguredEndpoints)
    val signedInUser = pluginMeta?.authState
        ?.takeIf { it.loggedIn }
        ?.account?.nickname?.trim()?.takeIf { it.isNotEmpty() }
    val versionSuffix = pluginMeta?.version?.trim()?.takeIf { it.isNotEmpty() }?.let { "v$it" }
    return when {
        signedInUser != null -> signedInAs(signedInUser)
        readiness == PluginReadiness.READY && pluginMeta?.authState?.loggedIn == true -> signedInLabel
        readiness == PluginReadiness.UNCONFIGURED -> notConfiguredLabel
        readiness == PluginReadiness.NEEDS_AUTH -> {
            val host = endpointInfo?.activeEndpointLabel?.takeIf { it.isNotBlank() }
            if (host != null) "$host · $notSignedInLabel" else notSignedInLabel
        }
        versionSuffix != null -> "$pluginFallbackLabel · $versionSuffix"
        else -> pluginFallbackLabel
    }
}

internal fun formatPluginOverviewSubtitle(
    pluginMeta: InstalledPlugin?,
    pluginPackageName: String?,
    pluginFallbackLabel: String,
    signedInAs: (String) -> String,
    signedInLabel: String,
    notConfiguredLabel: String,
    notSignedInLabel: String,
): String {
    val readiness = resolvePluginReadiness(pluginMeta)
    val sourceLabel = pluginPackageName?.trim()?.takeIf { it.isNotEmpty() }
        ?: pluginMeta?.name?.trim()?.takeIf { it.isNotEmpty() }
        ?: pluginFallbackLabel
    return buildList {
        add(sourceLabel)
        pluginMeta?.version?.takeIf { it.isNotBlank() }?.let { add("v$it") }
        when {
            pluginMeta?.authState?.loggedIn == true -> {
                val nick = pluginMeta.authState.account?.nickname?.takeIf { it.isNotBlank() }
                add(if (nick != null) signedInAs(nick) else signedInLabel)
            }
            readiness == PluginReadiness.UNCONFIGURED -> add(notConfiguredLabel)
            readiness == PluginReadiness.NEEDS_AUTH -> add(notSignedInLabel)
        }
    }.joinToString(" · ")
}

/**
 * Loads only non-secret `ENDPOINT_LIST` display labels for installed plugins that declare endpoint
 * variables. Secrets (passwords, API keys, cookies) are never read or retained.
 */
@Composable
internal fun rememberPluginEndpointDisplayMap(
    active: Boolean,
    pluginManager: PluginManager?,
    plugins: List<InstalledPlugin>,
): Map<String, PluginEndpointDisplayInfo> {
    val infoMap = remember { mutableStateMapOf<String, PluginEndpointDisplayInfo>() }
    val endpointPlugins = remember(plugins) {
        plugins.filter { it.hasEndpointListVariable() }
    }
    val key = remember(endpointPlugins) {
        endpointPlugins.map { "${it.pluginId}:${it.updatedAtEpochMs}:${it.authState.loggedIn}" }
    }
    LaunchedEffect(active, pluginManager, key) {
        if (!active || pluginManager == null || endpointPlugins.isEmpty()) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            endpointPlugins.associate { plugin ->
                val vars = runSuspendCatching { pluginManager.getUserVariables(plugin.pluginId) }
                    .getOrDefault(emptyMap())
                plugin.pluginId to extractEndpointDisplayInfo(plugin, vars)
            }
        }
        infoMap.clear()
        infoMap.putAll(loaded)
    }
    return infoMap
}

@Composable
internal fun QuickSwitcherDivider(color: Color) {
    AmHairlineDivider(
        modifier = Modifier.padding(vertical = 6.dp),
        startIndent = 14.dp,
        endIndent = 14.dp,
        color = color,
    )
}

@Composable
internal fun QuickSwitcherSectionHeader(text: String, color: Color) {
    Text(
        text = text,
        style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
        color = color,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
internal fun QuickSwitcherRow(
    target: String,
    testTag: String,
    title: String,
    subtitle: String,
    dotColor: Color,
    isActive: Boolean,
    trailingText: String?,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    accentColor: Color,
    leading: (@Composable () -> Unit)? = null,
    onClick: (String) -> Unit,
) {
    val cleanEntryId = target.removePrefix("server:")
    Row(
        modifier = Modifier
            .fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 50.dp)
            .testTag(testTag)
            .automationTarget("servers.quick_switcher.item", AutomationTargetType.BUTTON, label = title, dataId = cleanEntryId, entryId = cleanEntryId, selected = isActive, onClick = { onClick(target) })
            .mochiMenuTarget(key = target, enabled = true, onSelect = { onClick(target) })
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = { onClick(target) })
            .semantics { contentDescription = "$title, $subtitle" }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (leading != null) {
            leading()
        } else {
            Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor, CircleShape))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (leading != null) {
                    Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor, CircleShape))
                }
                Text(
                    text = title,
                    style = AmTheme.typography.subhead.copy(
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (isActive) accentColor else primaryTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Text(
                text = subtitle,
                style = AmTheme.typography.caption1.tabularNumbers,
                color = secondaryTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isActive) {
            Image(
                painter = rememberVectorPainter(WeiloMochiIcons.checkmark()),
                contentDescription = null,
                colorFilter = ColorFilter.tint(accentColor),
                modifier = Modifier.size(18.dp),
            )
        } else if (!trailingText.isNullOrBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = trailingText,
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                    color = accentColor,
                )
                Image(
                    painter = rememberVectorPainter(WeiloMochiIcons.chevronForward()),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(accentColor),
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}
