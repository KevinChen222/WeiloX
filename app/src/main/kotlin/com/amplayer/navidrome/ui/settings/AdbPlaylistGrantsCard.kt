package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.agent.LOCAL_ACCOUNT_REF
import com.amplayer.navidrome.automation.agent.resolvePluginAccountRef
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.automation.session.PlaylistScopeGrantKey
import com.amplayer.navidrome.core.automation.session.PlaylistScopePermissions
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.SettingsToggleRow
import com.amplayer.navidrome.ui.server.displayName
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.theme.MochiTheme

internal data class PlaylistGrantSourceEntry(
    val sourceKey: String,
    val displayName: String,
    val serverId: String,
    val accountRef: String,
    val accountLabel: String,
    val isActiveSource: Boolean,
    val isLocalSource: Boolean,
    val supportsRead: Boolean,
    val supportsWrite: Boolean,
)

internal fun buildPlaylistGrantSourceEntries(
    servers: List<ServerConfig>,
    installedPlugins: List<InstalledPlugin>,
    activeServerId: ServerId?,
    localAccountLabel: String,
    localNameResolver: (ServerConfig) -> String = { it.name },
): List<PlaylistGrantSourceEntry> {
    val localEntries = servers
        .filter { it.isLocalFolder }
        .map { server ->
            PlaylistGrantSourceEntry(
                sourceKey = server.id.value,
                displayName = localNameResolver(server),
                serverId = server.id.value,
                accountRef = LOCAL_ACCOUNT_REF,
                accountLabel = localAccountLabel,
                isActiveSource = activeServerId == server.id,
                isLocalSource = true,
                supportsRead = true,
                supportsWrite = true,
            )
        }
    val pluginEntries = installedPlugins.mapNotNull { plugin ->
        if (!plugin.isPrimarySource || !plugin.enabled || !plugin.authState.loggedIn) return@mapNotNull null
        val accountRef = resolvePluginAccountRef(plugin) ?: return@mapNotNull null
        val displayAccount = plugin.authState.account?.nickname?.trim()?.takeIf { it.isNotEmpty() }
            ?: plugin.authState.account?.id?.trim()?.takeIf { it.isNotEmpty() }
            ?: accountRef
        PlaylistGrantSourceEntry(
            sourceKey = plugin.pluginId,
            displayName = plugin.name,
            serverId = plugin.serverId.value,
            accountRef = accountRef,
            accountLabel = displayAccount,
            isActiveSource = activeServerId == plugin.serverId,
            isLocalSource = false,
            supportsRead = plugin.capabilities.supportsUserPlaylists || plugin.capabilities.supportsSearch,
            supportsWrite = plugin.capabilities.supportsPlaylistCreate || plugin.capabilities.supportsPlaylistEditTracks,
        )
    }
    return localEntries + pluginEntries
}

@Composable
internal fun AdbPlaylistGrantsCard(
    sessionManager: AdbAutomationSessionManager?,
    pluginManager: PluginManager?,
    sessionCoordinator: ServerSessionCoordinator?,
    snapshot: AdbSessionSnapshot,
    serverRepository: ServerRepository? = null,
) {
    val context = LocalContext.current
    val fallbackPlugins = remember { MutableStateFlow<ImmutableList<InstalledPlugin>>(persistentListOf()) }
    val installedPlugins by (pluginManager?.installedPlugins ?: fallbackPlugins).collectAsStateWithLifecycle()
    val fallbackServers = remember { MutableStateFlow<ImmutableList<ServerConfig>>(persistentListOf()) }
    val servers by (serverRepository?.servers ?: fallbackServers).collectAsStateWithLifecycle(initialValue = persistentListOf())
    val activeServerId = sessionCoordinator?.currentServerId()
    val localAccountLabel = stringResource(R.string.local_library_default_name)
    val grantEntries = remember(servers, installedPlugins, activeServerId, localAccountLabel, context) {
        buildPlaylistGrantSourceEntries(
            servers = servers,
            installedPlugins = installedPlugins,
            activeServerId = activeServerId,
            localAccountLabel = localAccountLabel,
            localNameResolver = { server -> server.displayName(context.resources) },
        )
    }

    WeiloMochiListSection(
        header = stringResource(R.string.settings_adb_playlist_grants_header),
        footer = stringResource(R.string.settings_adb_playlist_grants_footer),
        modifier = Modifier.testTag("settings_adb_playlist_grants_card"),
    ) {
        if (grantEntries.isEmpty()) {
            WeiloMochiListRow(
                title = stringResource(R.string.settings_adb_playlist_grants_empty_title),
                subtitle = stringResource(R.string.settings_adb_playlist_grants_empty_subtitle),
                modifier = Modifier.testTag("settings_adb_playlist_grants_empty"),
            )
        } else {
            for (entry in grantEntries) {
                val grantKey = PlaylistScopeGrantKey(entry.serverId, entry.accountRef)
                val currentPerms = snapshot.playlistGrants[grantKey] ?: PlaylistScopePermissions()
                AdbPlaylistGrantSourceBlock(
                    entry = entry,
                    snapshot = snapshot,
                    permissions = currentPerms,
                    onToggleRead = { enabled ->
                        applyPlaylistAccountGrant(
                            sessionManager = sessionManager,
                            snapshot = snapshot,
                            key = grantKey,
                            requiredScope = AdbAutomationScope.PLAYLIST_READ,
                            updated = currentPerms.copy(canRead = enabled),
                            enabled = enabled,
                        )
                    },
                    onToggleWrite = { enabled ->
                        applyPlaylistAccountGrant(
                            sessionManager = sessionManager,
                            snapshot = snapshot,
                            key = grantKey,
                            requiredScope = AdbAutomationScope.PLAYLIST_WRITE,
                            updated = currentPerms.copy(canWrite = enabled),
                            enabled = enabled,
                        )
                    },
                    onToggleNav = { enabled ->
                        applyPlaylistAccountGrant(
                            sessionManager = sessionManager,
                            snapshot = snapshot,
                            key = grantKey,
                            requiredScope = AdbAutomationScope.PLAYLIST_NAV,
                            updated = currentPerms.copy(canNavigateAfterWrite = enabled),
                            enabled = enabled,
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun AdbPlaylistGrantSourceBlock(
    entry: PlaylistGrantSourceEntry,
    snapshot: AdbSessionSnapshot,
    permissions: PlaylistScopePermissions,
    onToggleRead: (Boolean) -> Unit,
    onToggleWrite: (Boolean) -> Unit,
    onToggleNav: (Boolean) -> Unit,
) {
    val colors = AmTheme.colors
    val sessionActive = snapshot.isActive
    val readChecked = sessionActive &&
        AdbAutomationScope.PLAYLIST_READ in snapshot.grantedScopes &&
        permissions.canRead
    val writeChecked = sessionActive &&
        AdbAutomationScope.PLAYLIST_WRITE in snapshot.grantedScopes &&
        permissions.canWrite
    val navChecked = sessionActive &&
        AdbAutomationScope.PLAYLIST_NAV in snapshot.grantedScopes &&
        permissions.canNavigateAfterWrite

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_adb_playlist_grant_source_${entry.sourceKey}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = entry.displayName,
                    style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        R.string.settings_adb_playlist_grants_account_subtitle,
                        entry.accountLabel,
                    ),
                    style = MochiTheme.textStyles.footnote,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            MochiListStatusChip(
                text = stringResource(
                    when {
                        entry.isActiveSource -> R.string.settings_adb_playlist_grants_badge_active
                        entry.isLocalSource -> R.string.local_library_default_name
                        else -> R.string.settings_adb_playlist_grants_badge_signed_in
                    },
                ),
                containerColor = if (entry.isActiveSource) {
                    colors.brandPrimary.copy(alpha = if (colors.isDark) 0.24f else 0.14f)
                } else {
                    colors.labelTertiary.copy(alpha = if (colors.isDark) 0.20f else 0.12f)
                },
                contentColor = if (entry.isActiveSource) colors.brandPrimary else colors.labelSecondary,
            )
        }
        SettingsToggleRow(
            title = stringResource(R.string.settings_adb_playlist_grant_read_title),
            subtitle = stringResource(R.string.settings_adb_playlist_grant_read_subtitle),
            checked = readChecked,
            enabled = sessionActive && entry.supportsRead,
            testTag = "settings_adb_playlist_grant_read_${entry.sourceKey}",
            onCheckedChange = onToggleRead,
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_adb_playlist_grant_write_title),
            subtitle = stringResource(
                if (entry.supportsWrite) {
                    R.string.settings_adb_playlist_grant_write_subtitle
                } else {
                    R.string.settings_adb_playlist_grant_write_unsupported_subtitle
                },
            ),
            checked = writeChecked,
            enabled = sessionActive && entry.supportsWrite,
            testTag = "settings_adb_playlist_grant_write_${entry.sourceKey}",
            onCheckedChange = onToggleWrite,
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_adb_playlist_grant_nav_title),
            subtitle = stringResource(R.string.settings_adb_playlist_grant_nav_subtitle),
            checked = navChecked,
            enabled = sessionActive,
            testTag = "settings_adb_playlist_grant_nav_${entry.sourceKey}",
            onCheckedChange = onToggleNav,
        )
    }
}

private fun applyPlaylistAccountGrant(
    sessionManager: AdbAutomationSessionManager?,
    snapshot: AdbSessionSnapshot,
    key: PlaylistScopeGrantKey,
    requiredScope: AdbAutomationScope,
    updated: PlaylistScopePermissions,
    enabled: Boolean,
) {
    if (sessionManager == null || !snapshot.isActive) return
    // Enabling an account grant activates the matching session-only playlist scope without touching pre-auth.
    if (enabled && requiredScope !in snapshot.grantedScopes) {
        sessionManager.setScopeEnabled(requiredScope, true)
    }
    sessionManager.grantPlaylistScope(key, updated)
    DebugEventRecorder.log(
        "SETTINGS",
        "ADB playlist grant ${requiredScope.wireName} for ${key.serverId} -> $enabled",
    )
}
