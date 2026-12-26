package com.amplayer.navidrome.ui.plugin

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.sync.ServerScrobbleDiagnosticsSnapshot
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.ScrobbleSubmissionTiming
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.settings.ScrobbleUiEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.theme.MochiTheme

internal const val TARGET_PLUGIN_SCROBBLE_SYNC: String = "servers.plugin.detail.scrobble_sync"
internal const val TARGET_PLUGIN_SCROBBLE_STATUS: String = "servers.plugin.detail.scrobble_status"

@Composable
internal fun PluginScrobbleSection(
    plugin: InstalledPlugin,
    modifier: Modifier = Modifier,
) {
    if (!plugin.isPrimarySource || !plugin.capabilities.supportsScrobble) return
    val context = LocalContext.current
    val entryPoint: ScrobbleUiEntryPoint? = remember(context) {
        try {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                ScrobbleUiEntryPoint::class.java,
            )
        } catch (_: Throwable) {
            null
        }
    }
    val settings by (entryPoint?.playbackSettingsRepository()?.settings ?: remember { MutableStateFlow(PlaybackSettings()) })
        .collectAsStateWithLifecycle(initialValue = PlaybackSettings())
    val diagMap by (entryPoint?.scrobbleDiagnostics()?.snapshots ?: remember { MutableStateFlow(emptyMap()) })
        .collectAsStateWithLifecycle(initialValue = emptyMap())
    val serverDiag = diagMap[plugin.serverId] ?: ServerScrobbleDiagnosticsSnapshot(serverId = plugin.serverId)
    var pendingCount by remember(plugin.serverId) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(plugin.serverId, serverDiag, settings.scrobbleHistorySyncEnabled, settings.disabledScrobbleServerIds) {
        val repo = entryPoint?.syncMutationRepository() ?: return@LaunchedEffect
        pendingCount = runSuspendCatching {
            withContext(Dispatchers.IO) { repo.countPendingScrobbles(plugin.serverId) }
        }.getOrDefault(0)
    }

    PluginScrobbleSectionContent(
        policy = plugin.scrobblePolicy,
        globalSyncEnabled = settings.scrobbleHistorySyncEnabled,
        serverSyncEnabled = settings.isServerScrobbleSyncEnabled(plugin.serverId),
        pendingQueueCount = pendingCount,
        diagnostics = serverDiag,
        onSetServerSyncEnabled = { enabled ->
            DebugEventRecorder.log("SETTINGS", "PluginScrobbleSync(${plugin.pluginId}) -> $enabled")
            scope.launch {
                entryPoint?.playbackSettingsRepository()?.updateServerScrobbleSyncEnabled(plugin.serverId, enabled)
            }
        },
        modifier = modifier,
    )
}

@Composable
internal fun PluginScrobbleSectionContent(
    policy: PluginScrobblePolicy,
    globalSyncEnabled: Boolean,
    serverSyncEnabled: Boolean,
    pendingQueueCount: Int,
    diagnostics: ServerScrobbleDiagnosticsSnapshot,
    onSetServerSyncEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val toggleInteraction = remember { MutableInteractionSource() }
    val timingLabel = when (policy.submissionTiming) {
        ScrobbleSubmissionTiming.THRESHOLD -> stringResource(R.string.plugin_scrobble_timing_threshold)
        ScrobbleSubmissionTiming.TRACK_END -> stringResource(R.string.plugin_scrobble_timing_track_end)
    }
    val policySummary = if (policy.supportsPodcastProgress) {
        stringResource(
            R.string.plugin_scrobble_policy_summary_with_podcast,
            timingLabel,
            policy.effectiveMaxBatchSize,
            policy.effectivePodcastProgressIntervalSec,
        )
    } else {
        stringResource(
            R.string.plugin_scrobble_policy_summary,
            timingLabel,
            policy.effectiveMaxBatchSize,
        )
    }
    val pendingLabel = if (pendingQueueCount > 0) {
        stringResource(R.string.plugin_scrobble_pending_count, pendingQueueCount)
    } else {
        stringResource(R.string.plugin_scrobble_pending_empty)
    }
    val footerText = if (!globalSyncEnabled) {
        stringResource(R.string.plugin_scrobble_section_footer_global_off)
    } else {
        stringResource(R.string.plugin_scrobble_section_footer_active)
    }
    val statusAutomationValue = buildString {
        append("global=").append(globalSyncEnabled)
        append(",server=").append(serverSyncEnabled)
        append(",pending=").append(pendingQueueCount)
        diagnostics.lastFailureCode?.let { append(",lastFailure=").append(it) }
    }

    WeiloMochiListSection(
        header = stringResource(R.string.plugin_scrobble_section_header),
        footer = footerText,
        modifier = modifier,
    ) {
        WeiloMochiListRow(
            title = stringResource(R.string.plugin_scrobble_sync_title),
            subtitle = stringResource(R.string.plugin_scrobble_sync_subtitle),
            trailing = {
                WeiloMochiSwitch(
                    checked = serverSyncEnabled,
                    onCheckedChange = onSetServerSyncEnabled,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            },
            modifier = Modifier
                .testTag("plugin_detail_scrobble_sync_switch")
                .automationTarget(
                    id = TARGET_PLUGIN_SCROBBLE_SYNC,
                    type = AutomationTargetType.SWITCH,
                    checked = serverSyncEnabled,
                    onClick = { onSetServerSyncEnabled(!serverSyncEnabled) },
                )
                .toggleable(
                    value = serverSyncEnabled,
                    interactionSource = toggleInteraction,
                    indication = null,
                    role = Role.Switch,
                    onValueChange = onSetServerSyncEnabled,
                ),
        )
        WeiloMochiListRow(
            title = stringResource(R.string.plugin_scrobble_policy_title),
            value = policySummary,
            modifier = Modifier.testTag("plugin_detail_scrobble_policy_row"),
        )
        WeiloMochiListRow(
            title = stringResource(R.string.plugin_scrobble_pending_title),
            value = pendingLabel,
            modifier = Modifier
                .testTag("plugin_detail_scrobble_pending_row")
                .automationTarget(
                    id = TARGET_PLUGIN_SCROBBLE_STATUS,
                    type = AutomationTargetType.CUSTOM,
                    value = statusAutomationValue,
                ),
        )
        diagnostics.lastFailureCode?.takeIf { it.isNotBlank() }?.let { failureCode ->
            val failureText = when {
                diagnostics.isPausedForAuth -> stringResource(R.string.plugin_scrobble_status_auth_paused, failureCode)
                diagnostics.isCoolingDown -> stringResource(R.string.plugin_scrobble_status_rate_limited, failureCode)
                else -> stringResource(R.string.plugin_scrobble_status_failed, failureCode)
            }
            PluginDetailMultilineInfoRow(
                title = stringResource(R.string.plugin_scrobble_status_title),
                subtitle = failureText,
                modifier = Modifier.testTag("plugin_detail_scrobble_failure_row"),
            )
        }
    }
}

@Composable
internal fun PluginDetailMultilineInfoRow(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    subtitleMaxLines: Int = 4,
) {
    val colors = AmTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = MochiListDefaults.RowPadding,
                vertical = 12.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            style = MochiTheme.textStyles.body,
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = MochiTheme.textStyles.subhead,
            color = colors.labelSecondary,
            maxLines = subtitleMaxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
