package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.uiAutomationTarget
import com.amplayer.navidrome.core.automation.mcp.LoopbackMcpServer
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.DetailCornerCircleButton
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.SettingsChip
import com.amplayer.navidrome.ui.SettingsToggleRow
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.rememberTopChromeBackdropMaxRecordHeightPxProvider
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.overscroll.mochiContainedScroll
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.theme.MochiTheme

private const val DEFAULT_SESSION_MINUTES = 15
private const val MILLIS_PER_MINUTE = 60_000L
private const val COUNTDOWN_REFRESH_INTERVAL_MS = 1_000L

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface AdbTestSessionEntryPoint {
    fun adbAutomationSessionManager(): AdbAutomationSessionManager
    fun adbPreAuthStore(): AdbPreAuthStore
    fun adbPreAuthSessionController(): AdbPreAuthSessionController
    fun optionalPluginManager(): Optional<PluginManager>
    fun serverSessionCoordinator(): ServerSessionCoordinator
    fun loopbackMcpServer(): LoopbackMcpServer
}

@Composable
internal fun rememberAdbTestSessionEntryPoint(): AdbTestSessionEntryPoint? {
    val context = LocalContext.current
    return remember(context) {
        val appContext = context.applicationContext ?: context
        try {
            EntryPointAccessors.fromApplication(appContext, AdbTestSessionEntryPoint::class.java)
        } catch (_: IllegalStateException) {
            null
        }
    }
}

@Composable
internal fun rememberAdbAutomationSessionManager(): AdbAutomationSessionManager? =
    rememberAdbTestSessionEntryPoint()?.adbAutomationSessionManager()

@Composable
internal fun AdbTestSessionSettingsPage(
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val density = LocalDensity.current
    val toastController = LocalWeiloToastController.current
    val entryPoint = rememberAdbTestSessionEntryPoint()
    val sessionManager = entryPoint?.adbAutomationSessionManager()
    val preAuthStore = entryPoint?.adbPreAuthStore()
    val preAuthSessionController = entryPoint?.adbPreAuthSessionController()
    val fallbackFlow = remember { MutableStateFlow(AdbSessionSnapshot()) }
    val snapshot by (sessionManager?.sessionState ?: fallbackFlow).collectAsStateWithLifecycle()
    var selectedDurationMinutes by rememberSaveable { mutableIntStateOf(DEFAULT_SESSION_MINUTES) }

    // Poll expiry only while this page is composed and a session is active.
    LaunchedEffect(sessionManager, snapshot.isActive, snapshot.expiresAtElapsedMs) {
        if (sessionManager == null || !snapshot.isActive) return@LaunchedEffect
        while (true) {
            val updated = sessionManager.refreshExpiryIfNeeded()
            if (!updated.isActive) break
            delay(COUNTDOWN_REFRESH_INTERVAL_MS)
        }
    }

    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val pageOverscroll = rememberMochiOverscrollEffect()
    val topBarBackdrop = rememberLiquidBackdrop()
    val isNavTransitioning = LocalIsNavTransitioning.current
    val popoverTracker = LocalSettingsPopoverBackdropTracker.current
    val isScrolled by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
    }
    val topBarBackdropEnabled = isScrolled || isNavTransitioning || popoverTracker?.isActive == true
    val freezeTopBlur = { isNavTransitioning || popoverTracker?.isActive == true }
    val canSampleTopBar = { !isNavTransitioning && topBarBackdropEnabled }
    val topBlurFadeDistancePx = with(density) { 18.dp.toPx().coerceAtLeast(1f) }
    val topBarBlurAlphaProvider: () -> Float = remember(listState, topBlurFadeDistancePx) {
        {
            when {
                listState.firstVisibleItemIndex > 0 -> 1f
                listState.firstVisibleItemScrollOffset <= 0 -> 0f
                else -> (listState.firstVisibleItemScrollOffset.toFloat() / topBlurFadeDistancePx).coerceIn(0f, 1f)
            }
        }
    }
    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
    RegisterAutomationScrollContainer(containerId = "settings.adb_test_session", listState = listState)
    val adbSessionTitle = stringResource(R.string.settings_adb_session_title)
    val onToggleScope: (AdbAutomationScope, Boolean) -> Unit = { scope, enabled ->
        sessionManager?.setScopeEnabled(scope, enabled)
        DebugEventRecorder.log("SETTINGS", "ADB scope ${scope.wireName} -> $enabled")
    }

    Box(
        modifier = modifier.fillMaxSize().background(colors.bgGroupedPrimary)
            .uiAutomationTarget(targetId = "settings.adb_test_session", role = "region", label = adbSessionTitle, interactive = false)
            .testTag("settings_adb_test_session_page"),
    ) {
        LazyColumn(
            state = listState,
            overscrollEffect = pageOverscroll,
            modifier = Modifier.fillMaxSize()
                .liquidGlassSource(backdrop = topBarBackdrop, enabled = topBarBackdropEnabled, freezeRecording = freezeTopBlur, maxRecordHeightPxProvider = topBarMaxRecordHeightProvider)
                .mochiContainedScroll(pageOverscroll)
                .testTag("settings_adb_test_session_list"),
            contentPadding = PaddingValues(start = SettingsSubPageMetrics.HorizontalPadding, end = SettingsSubPageMetrics.HorizontalPadding, top = 74.dp, bottom = navBottomPadding + SettingsSubPageMetrics.BottomClearanceExtra),
            verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
        ) {
            item(key = "adb_session_control") {
                AdbSessionControlSection(
                    snapshot = snapshot,
                    selectedDurationMinutes = selectedDurationMinutes,
                    onSelectDurationMinutes = { selectedDurationMinutes = it },
                    onStartSession = {
                        sessionManager?.startSession(
                            scopes = setOf(AdbAutomationScope.UI_READ_NAV),
                            ttlMs = selectedDurationMinutes * MILLIS_PER_MINUTE,
                            enableMcpBridge = false,
                        )
                        DebugEventRecorder.log("SETTINGS", "ADB session started (${selectedDurationMinutes}m)")
                        toastController.showSuccess(
                            context.getString(R.string.settings_adb_session_started_toast, selectedDurationMinutes),
                        )
                    },
                    onRevokeSession = {
                        sessionManager?.revokeSession()
                        DebugEventRecorder.log("SETTINGS", "ADB session revoked by user")
                        toastController.showInfo(context.getString(R.string.settings_adb_session_revoked_toast))
                    },
                )
            }
            item(key = "adb_preauth_section") {
                AdbPreAuthSettingsSection(
                    preAuthStore = preAuthStore,
                    preAuthSessionController = preAuthSessionController,
                    sessionActive = snapshot.isActive,
                )
            }
            item(key = "adb_session_core_scopes") {
                WeiloMochiListSection(
                    header = stringResource(R.string.settings_adb_scopes_core_header),
                    footer = stringResource(R.string.settings_adb_scopes_core_footer),
                ) {
                    AdbScopeToggleRows(ADB_CORE_SCOPE_SPECS, snapshot, onToggleScope)
                }
            }
            item(key = "adb_session_plugin_test_scopes") { AdbPluginTestScopeSection(entryPoint, snapshot) }
            item(key = "adb_session_playlist_bridge_scopes") {
                WeiloMochiListSection(
                    header = stringResource(R.string.settings_adb_scopes_playlist_bridge_header),
                    footer = stringResource(R.string.settings_adb_scopes_playlist_bridge_footer),
                ) {
                    AdbScopeToggleRows(ADB_PLAYLIST_SCOPE_SPECS, snapshot, onToggleScope)
                    SettingsToggleRow(
                        title = stringResource(R.string.settings_adb_scope_mcp_loopback_title),
                        subtitle = stringResource(R.string.settings_adb_scope_mcp_loopback_subtitle),
                        checked = snapshot.isActive && snapshot.mcpBridgeEnabled,
                        enabled = snapshot.isActive,
                        testTag = "settings_adb_scope_mcp_loopback",
                        onCheckedChange = { enabled ->
                            sessionManager?.setMcpBridgeEnabled(enabled)
                            DebugEventRecorder.log("SETTINGS", "ADB scope mcp_loopback -> $enabled")
                        },
                    )
                }
            }
            item(key = "adb_session_mcp_bridge") {
                AdbMcpBridgeCard(sessionManager, entryPoint?.loopbackMcpServer(), snapshot)
            }
            item(key = "adb_session_playlist_grants") {
                AdbPlaylistGrantsCard(
                    sessionManager = sessionManager,
                    pluginManager = entryPoint?.optionalPluginManager()?.orElse(null),
                    sessionCoordinator = entryPoint?.serverSessionCoordinator(),
                    snapshot = snapshot,
                )
            }
            item(key = "adb_session_security_notice") {
                AdbSecurityNoticeSection()
            }
        }

        AdbTestSessionTopBar(
            topBarBackdrop = topBarBackdrop,
            topBarBlurAlphaProvider = topBarBlurAlphaProvider,
            canSampleTopBar = canSampleTopBar,
            onBack = onBack,
            onCloseSettings = onCloseSettings,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

@Composable
private fun AdbTestSessionTopBar(
    topBarBackdrop: LiquidBackdrop,
    topBarBlurAlphaProvider: () -> Float,
    canSampleTopBar: () -> Boolean,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    Box(modifier = modifier.fillMaxWidth()) {
        AmTopProgressiveScrim(
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .height(SettingsSubPageMetrics.SheetScrimHeight),
            baseColor = colors.bgGroupedPrimary,
            alphaProvider = topBarBlurAlphaProvider,
            backdrop = topBarBackdrop,
            enableProgressiveBlur = true,
            canSampleBackdrop = canSampleTopBar,
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier.width(36.dp).height(4.5.dp).clip(CircleShape)
                    .background(colors.labelTertiary.copy(alpha = 0.45f), CircleShape),
            )
            Spacer(modifier = Modifier.height(6.dp))
            Box(modifier = Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 16.dp)) {
                val cornerGlassSpec = remember(colors.isDark) {
                    resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
                }
                DetailCornerCircleButton(
                    onClick = onBack,
                    spec = cornerGlassSpec,
                    backdrop = topBarBackdrop,
                    contentDescription = stringResource(R.string.settings_adb_session_back_desc),
                    testTag = "adb_session_back_button",
                    size = 36.dp,
                    canSampleBackdrop = canSampleTopBar,
                    modifier = Modifier.align(Alignment.CenterStart),
                ) {
                    Image(
                        painter = rememberVectorPainter(WeiloMochiIcons.chevronBack()),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.labelPrimary),
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = stringResource(R.string.settings_adb_session_title),
                    style = AmTheme.typography.navInlineTitle,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.Center)
                        .padding(horizontal = SettingsSubPageMetrics.InlineTitleHorizontalClearance)
                        .testTag("adb_session_title"),
                )
                DetailCornerCircleButton(
                    onClick = onCloseSettings,
                    spec = cornerGlassSpec,
                    backdrop = topBarBackdrop,
                    contentDescription = stringResource(R.string.settings_done),
                    testTag = "adb_session_done_button",
                    size = 36.dp,
                    canSampleBackdrop = canSampleTopBar,
                    modifier = Modifier.align(Alignment.CenterEnd),
                ) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.Close),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.labelPrimary),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AdbSessionControlSection(
    snapshot: AdbSessionSnapshot,
    selectedDurationMinutes: Int,
    onSelectDurationMinutes: (Int) -> Unit,
    onStartSession: () -> Unit,
    onRevokeSession: () -> Unit,
) {
    val colors = AmTheme.colors
    val statusBadgeText = stringResource(
        if (snapshot.isActive) R.string.settings_adb_session_state_active else R.string.settings_adb_session_state_inactive,
    )
    val remainingDisplay = if (snapshot.isActive) {
        formatAdbSessionRemainingDuration(snapshot.remainingDurationMs)
    } else {
        stringResource(R.string.settings_adb_session_remaining_none)
    }
    val badgeContainer = if (snapshot.isActive) {
        colors.brandPrimary.copy(alpha = if (colors.isDark) 0.24f else 0.14f)
    } else {
        colors.labelTertiary.copy(alpha = if (colors.isDark) 0.20f else 0.12f)
    }

    WeiloMochiListSection(
        header = stringResource(R.string.settings_adb_session_control_header),
        footer = stringResource(R.string.settings_adb_session_control_footer),
    ) {
        WeiloMochiListRow(
            title = stringResource(R.string.settings_adb_session_state_title),
            trailing = {
                MochiListStatusChip(
                    text = statusBadgeText,
                    containerColor = badgeContainer,
                    contentColor = if (snapshot.isActive) colors.brandPrimary else colors.labelSecondary,
                    modifier = Modifier.testTag("settings_adb_session_status_badge"),
                )
            },
        )
        WeiloMochiListRow(
            title = stringResource(R.string.settings_adb_session_remaining_title),
            value = remainingDisplay,
            modifier = Modifier.testTag("settings_adb_session_remaining_row"),
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_adb_session_duration_title),
                style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.Medium),
                color = colors.labelSecondary,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (preset in ADB_DURATION_PRESETS) {
                    SettingsChip(
                        label = stringResource(preset.labelRes),
                        selected = selectedDurationMinutes == preset.minutes,
                        onClick = { onSelectDurationMinutes(preset.minutes) },
                        modifier = Modifier.weight(1f).testTag(preset.testTag),
                    )
                }
            }
            WeiloMochiButton(
                onClick = onStartSession,
                style = if (snapshot.isActive) MochiButtonStyle.Tonal else MochiButtonStyle.Filled,
                hapticOnClick = true,
                modifier = Modifier.fillMaxWidth().testTag("settings_adb_session_start_button"),
            ) {
                Text(
                    text = stringResource(
                        if (snapshot.isActive) R.string.settings_adb_session_restart_button else R.string.settings_adb_session_start_button,
                    ),
                    style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                )
            }
            WeiloMochiButton(
                onClick = onRevokeSession,
                enabled = snapshot.isActive,
                style = if (snapshot.isActive) MochiButtonStyle.Filled else MochiButtonStyle.Tonal,
                destructive = true,
                hapticOnClick = true,
                modifier = Modifier.fillMaxWidth().testTag("settings_adb_session_revoke_button"),
            ) {
                Text(
                    text = stringResource(R.string.settings_adb_session_end_current_button),
                    style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                )
            }
            Text(
                text = stringResource(R.string.settings_adb_session_end_current_hint),
                style = MochiTheme.textStyles.footnote,
                color = colors.labelSecondary,
            )
        }
    }
}

@Composable
private fun AdbScopeToggleRows(
    specs: List<AdbScopeToggleSpec>,
    snapshot: AdbSessionSnapshot,
    onToggleScope: (AdbAutomationScope, Boolean) -> Unit,
) {
    val active = snapshot.isActive
    for (spec in specs) {
        SettingsToggleRow(
            title = stringResource(spec.titleRes),
            subtitle = stringResource(spec.subtitleRes),
            checked = active && spec.scope in snapshot.grantedScopes,
            enabled = active,
            testTag = spec.testTag,
            onCheckedChange = { onToggleScope(spec.scope, it) },
        )
    }
}

@Composable
private fun AdbSecurityNoticeSection() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        WeiloMochiTipBanner(
            title = stringResource(R.string.settings_adb_security_banner_title),
            message = stringResource(R.string.settings_adb_security_banner_message),
            tone = WeiloTipBannerTone.Info,
            modifier = Modifier.testTag("settings_adb_security_banner"),
        )
        WeiloMochiListSection(header = stringResource(R.string.settings_adb_security_header)) {
            WeiloMochiListRow(
                title = stringResource(R.string.settings_adb_security_memory_title),
                subtitle = stringResource(R.string.settings_adb_security_memory_subtitle),
            )
            WeiloMochiListRow(
                title = stringResource(R.string.settings_adb_security_shell_title),
                subtitle = stringResource(R.string.settings_adb_security_shell_subtitle),
            )
        }
    }
}
