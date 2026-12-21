package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.BuildConfig
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHost
import com.amplayer.navidrome.core.contextmenu.rememberAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.data.AppLocaleController
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot
import com.amplayer.navidrome.ui.local.ConfirmedLocalFolderRemoval
import com.amplayer.navidrome.ui.local.LocalScannerSettingsSection
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.plugin.PluginDiagnosticLogExporter
import com.amplayer.navidrome.ui.settings.ColorOsKeepAliveHelper
import com.amplayer.navidrome.ui.settings.HifiDspSettingsPage
import com.amplayer.navidrome.ui.settings.HifiOutputSection
import com.amplayer.navidrome.ui.settings.LocalSettingsPopoverBackdropTracker
import com.amplayer.navidrome.ui.settings.NetworkQualitySection
import com.amplayer.navidrome.ui.settings.PerSourceStorageUiState
import com.amplayer.navidrome.ui.settings.PersonalizationSettingsPage
import com.amplayer.navidrome.ui.settings.PlaybackSettingsSection
import com.amplayer.navidrome.ui.settings.SettingsLyricsActions
import com.amplayer.navidrome.ui.settings.SettingsPersonalizationActions
import com.amplayer.navidrome.ui.settings.SettingsPersonalizationState
import com.amplayer.navidrome.ui.settings.SettingsPluginDiagnosticsActions
import com.amplayer.navidrome.ui.settings.SettingsPopoverBackdropTracker
import com.amplayer.navidrome.ui.settings.SettingsStorageActions
import com.amplayer.navidrome.ui.settings.SettingsStorageRefreshEffect
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.rememberSettingsBackupSection
import com.amplayer.navidrome.ui.settings.rememberSettingsStorageClearFeedbackState
import com.amplayer.navidrome.ui.settings.rememberSettingsStorageDisplayState
import com.amplayer.navidrome.ui.settings.resolveAppLanguageSelectionHandler
import com.amplayer.navidrome.update.UpdateCheckStatus
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.list.MochiListStatusChip

private enum class SettingsSubPage {
    ROOT,
    HIFI_DSP,
    CUSTOMIZATION,
}

@Composable
@Suppress("UNUSED_PARAMETER")
fun SettingsCenterScreen(
    activeServer: ServerConfig?,
    serverCount: Int,
    themeMode: AmThemeMode,
    glassTier: LiquidGlassTier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
    playbackSettings: PlaybackSettings,
    lyricsPreferences: LyricsPreferences = LyricsPreferences(),
    onBack: () -> Unit,
    onSelectThemeMode: (AmThemeMode) -> Unit,
    onSelectGlassTier: (LiquidGlassTier) -> Unit = {},
    glassBlurStrength: Float = AppUiPrefsSnapshot.DEFAULT_GLASS_BLUR_STRENGTH,
    onSetGlassBlurStrength: (Float) -> Unit = {},
    fontSection: @Composable () -> Unit,
    onUpdateWifiProfile: (TranscodeProfile) -> Unit,
    onUpdateCellularProfile: (TranscodeProfile) -> Unit,
    onUpdateStreamingQualityCeiling: (AudioQualityTier) -> Unit = {},
    onUpdateReplayGainMode: (ReplayGainMode) -> Unit,
    onUpdateReplayGainPreAmpDb: (Double) -> Unit,
    onUpdateCrossfadeDurationSec: (Int) -> Unit,
    onUpdateCrossfadeMode: (CrossfadeMode, Int?) -> Unit = { mode, sec ->
        when (mode) {
            CrossfadeMode.OFF -> onUpdateCrossfadeDurationSec(0)
            CrossfadeMode.FIXED -> onUpdateCrossfadeDurationSec((sec ?: 3).coerceAtLeast(1))
            CrossfadeMode.AUTOMIX -> Unit
        }
    },
    lyricsActions: SettingsLyricsActions = SettingsLyricsActions(),
    storageStats: StorageStatsSnapshot = StorageStatsSnapshot(),
    perSourceStorageStats: PerSourceStorageUiState = PerSourceStorageUiState(),
    otherCacheLimitMb: Int = AppUiPrefsSnapshot.DEFAULT_OTHER_CACHE_LIMIT_MB,
    cacheRefreshPreset: CacheRefreshPreset = CacheRefreshPreset.STANDARD,
    storageActions: SettingsStorageActions = SettingsStorageActions(),
    localFolders: ImmutableList<LocalFolderStats> = persistentListOf(),
    isLocalScanning: Boolean = false,
    onAddLocalFolder: (folderUri: String) -> Unit = {},
    onToggleLocalFolderEnabled: (folderUri: String, enabled: Boolean) -> Unit = { _, _ -> },
    onRemoveLocalFolder: (folderUri: String) -> Unit = {},
    onRescanActiveLocalFolder: () -> Unit = {},
    onOpenServerManager: () -> Unit,
    onOpenLicenses: () -> Unit,
    onSignOut: () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
    avatarSection: @Composable () -> Unit = {},
    confirmedLocalFolderRemoval: ConfirmedLocalFolderRemoval? = null,
    backupSection: (@Composable () -> Unit)? = null,
    activeRouteRuntime: ServerRouteRuntimeState? = null,
    onDirectBypass: (Boolean) -> Unit = {},
    onUpdateOutputBackendPreference: (AudioOutputBackendPreference) -> Unit = {},
    onUpdateBufferProfile: (AudioBufferProfile) -> Unit = {},
    onUpdateDsdOutputMode: (DsdOutputMode) -> Unit = {},
    onUpdateDspSettings: (DspSettings) -> Unit = {},
    onSetPerDeviceProfilesEnabled: (Boolean) -> Unit = {},
    onUpdatePerDeviceProfile: (PerDeviceAudioProfile) -> Unit = {},
    onSetBackgroundCatalogSyncEnabled: (ServerId, Boolean) -> Unit = { _, _ -> },
    onRebuildCatalogIndex: () -> Unit = {},
    showBackdropScrim: Boolean = true,
    onDismissDragProgress: ((Float) -> Unit)? = null,
    personalizationState: SettingsPersonalizationState = SettingsPersonalizationState(),
    personalizationActions: SettingsPersonalizationActions = SettingsPersonalizationActions(),
    pluginDiagnostics: SettingsPluginDiagnosticsActions = SettingsPluginDiagnosticsActions(),
    updateCheckStatus: UpdateCheckStatus = UpdateCheckStatus.Idle,
    onCheckForUpdatesManually: () -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    // G2 continuous top-corner clip backed by MochiContinuity convex fast path.
    val sheetShape = AmHardwareShapes.SheetTop
    var showPluginDiagnosticsDialog by remember { mutableStateOf(false) }
    var allPluginLogCount by remember { mutableIntStateOf(0) }
    val diagShareChooserTitle = stringResource(R.string.plugin_diag_share_chooser_title)
    val diagExportSuccessMsg = stringResource(R.string.plugin_diag_export_success)
    val diagExportFailedMsg = stringResource(R.string.plugin_diag_export_failed)
    val diagShareFailedMsg = stringResource(R.string.plugin_diag_share_failed)
    val diagClearedToastMsg = stringResource(R.string.plugin_diag_cleared_toast)
    LaunchedEffect(pluginDiagnostics, showPluginDiagnosticsDialog) {
        if (pluginDiagnostics.isAvailable) {
            allPluginLogCount = pluginDiagnostics.getDiagnosticLogCount()
        }
    }
    val resolvedAppLanguage = personalizationState.appLanguage
        ?: remember(context) { AppLocaleController.readCurrentLanguagePreference(context) }
    val resolvedOnSelectAppLanguage = remember(context, personalizationActions.onSelectAppLanguage) {
        resolveAppLanguageSelectionHandler(
            explicitHandler = personalizationActions.onSelectAppLanguage,
            vmHandler = null,
            localFallback = { next -> AppLocaleController.applyLanguage(context, next) },
        )
    }
    var showRebuildIndexConfirm by remember { mutableStateOf(false) }
    val resolvedStorageActions = remember(storageActions) {
        storageActions.copy(requestRebuildIndex = { showRebuildIndexConfirm = true })
    }
    val storageClearFeedbackState = rememberSettingsStorageClearFeedbackState(
        activeServerId = activeServer?.id,
        onSourceSwitched = resolvedStorageActions.clearScopedStorageFeedback,
    )
    val storageOwnerKey = resolvedStorageActions.refreshPerSourceStorageStats
        .takeIf { resolvedStorageActions.hasPerSourceStorageOwner }
    LaunchedEffect(storageOwnerKey, resolvedStorageActions.clearScopedStorageFeedback) {
        if (storageOwnerKey != null) {
            resolvedStorageActions.clearScopedStorageFeedback()
        }
    }
    SettingsStorageRefreshEffect(storageOwnerKey, storageStats.statsGeneration, activeServer?.id) {
        resolvedStorageActions.refreshPerSourceStorageStats()
    }
    var activeSubPage by rememberSaveable { mutableStateOf(SettingsSubPage.ROOT) }
    var subPageNavForward by remember { mutableStateOf(true) }
    val hifiDspListState = rememberLazyListState()
    val personalizationListState = rememberLazyListState()
    val settingsContextMenuState = rememberAmContextMenuState()
    val settingsMenuBackdrop = rememberLiquidBackdrop()
    val rootTopBarBackdrop = rememberLiquidBackdrop()
    val settingsPopoverBackdropTracker = remember { SettingsPopoverBackdropTracker() }
    val settingsDialogTracker = rememberModalBackdropDemandTracker()
    val isOuterNavTransitioning = LocalIsNavTransitioning.current
    val sheetOverscroll = rememberMochiOverscrollEffect()
    val dragOffsetPx = remember { Animatable(0f) }
    val dragScope = rememberCoroutineScope()
    val exportAllPluginLogsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(PluginDiagnosticLogExporter.FILE_MIME_TYPE),
    ) { targetUri ->
        if (!pluginDiagnostics.isAvailable || targetUri == null) return@rememberLauncherForActivityResult
        dragScope.launch {
            val writeResult = runSuspendCatching {
                val reportText = pluginDiagnostics.buildDiagnosticReport()
                withContext(Dispatchers.IO) {
                    PluginDiagnosticLogExporter.writeReportToUri(context, targetUri, reportText).getOrThrow()
                }
            }
            writeResult
                .onSuccess { toastController.showSuccess(diagExportSuccessMsg) }
                .onFailure { toastController.showError(diagExportFailedMsg) }
        }
    }
    val dismissThresholdPx = with(density) { 110.dp.toPx() }
    val maxScrimFadePx = with(density) { 320.dp.toPx() }.coerceAtLeast(1f)
    LaunchedEffect(dragOffsetPx.value, onDismissDragProgress, maxScrimFadePx) {
        onDismissDragProgress?.invoke((dragOffsetPx.value / maxScrimFadePx).coerceIn(0f, 1f))
    }
    val sheetPullToDismissConnection = remember(listState, dragOffsetPx, dismissThresholdPx, dragScope, onBack) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val currentDrag = dragOffsetPx.value
                if (currentDrag > 0f && available.y < 0f) {
                    val next = (currentDrag + available.y).coerceAtLeast(0f)
                    val consumedY = next - currentDrag
                    dragScope.launch(start = CoroutineStart.UNDISPATCHED) { dragOffsetPx.snapTo(next) }
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
                if (available.y > 0f && (atTop || dragOffsetPx.value > 0f)) {
                    val next = (dragOffsetPx.value + available.y).coerceAtLeast(0f)
                    dragScope.launch(start = CoroutineStart.UNDISPATCHED) { dragOffsetPx.snapTo(next) }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                val currentDrag = dragOffsetPx.value
                if (currentDrag > 0f) {
                    if (currentDrag >= dismissThresholdPx || available.y > 1400f) {
                        onBack()
                    } else {
                        dragOffsetPx.animateTo(0f, AmMotion.SoftFadeSpring)
                    }
                    return available
                }
                return Velocity.Zero
            }
        }
    }
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val sheetRimColor = if (colors.isDark) {
        Color.White.copy(alpha = 0.14f)
    } else {
        Color.White.copy(alpha = 0.72f)
    }

    DisposableEffect(settingsContextMenuState) {
        onDispose { settingsContextMenuState.dismissImmediately() }
    }

    BackHandler {
        when {
            settingsContextMenuState.isVisible -> settingsContextMenuState.dismiss()
            activeSubPage != SettingsSubPage.ROOT -> {
                subPageNavForward = false
                activeSubPage = SettingsSubPage.ROOT
            }
            else -> onBack()
        }
    }

    val hasSettingsOverlay = settingsContextMenuState.isOverlayActive ||
        settingsPopoverBackdropTracker.isActive ||
        settingsDialogTracker.isActive
    val isRootTopBarScrolled by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    val topBlurFadeDistancePx = with(density) { 18.dp.toPx().coerceAtLeast(1f) }
    val rootTopBarBlurAlphaProvider: () -> Float = remember(listState, topBlurFadeDistancePx) {
        {
            when {
                listState.firstVisibleItemIndex > 0 -> 1f
                listState.firstVisibleItemScrollOffset <= 0 -> 0f
                else -> (listState.firstVisibleItemScrollOffset.toFloat() / topBlurFadeDistancePx).coerceIn(0f, 1f)
            }
        }
    }

    CompositionLocalProvider(
        LocalLiquidBackdrop provides settingsMenuBackdrop,
        LocalSettingsPopoverBackdropTracker provides settingsPopoverBackdropTracker,
        LocalModalBackdropDemandTracker provides settingsDialogTracker,
    ) {
        ProvideWeiloMochiBackdrop(settingsMenuBackdrop) {
            AmContextMenuHost(
                state = settingsContextMenuState,
                modifier = modifier.fillMaxSize(),
            ) {
                val backup = backupSection ?: rememberSettingsBackupSection()
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (showBackdropScrim) {
                                Modifier.drawBehind {
                                    val dragProgress = (dragOffsetPx.value / maxScrimFadePx).coerceIn(0f, 1f)
                                    val scrimAlpha = (if (colors.isDark) 0.56f else 0.36f) * (1f - dragProgress * 0.75f)
                                    drawRect(Color.Black.copy(alpha = scrimAlpha))
                                }
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    // Tapping the top revealed scrim band dismisses the sheet.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .height(16.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onBack,
                            ),
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .padding(top = 12.dp)
                            .graphicsLayer {
                                translationY = dragOffsetPx.value.coerceAtLeast(0f)
                            }
                            .clip(sheetShape)
                            .background(colors.bgGroupedPrimary, sheetShape)
                            .border(width = 0.6.dp, color = sheetRimColor, shape = sheetShape)
                            .liquidGlassSource(
                                backdrop = settingsMenuBackdrop,
                                enabled = hasSettingsOverlay,
                            )
                            .testTag("settings_center_screen"),
                    ) {
                        IosParallaxNavHost(
                            targetState = activeSubPage,
                            isRootSwitch = false,
                            isForward = subPageNavForward,
                            contentKey = { it.name },
                            containerColor = colors.bgGroupedPrimary,
                            modifier = Modifier.fillMaxSize(),
                        ) { page ->
                            val isInnerNavTransitioning = LocalIsNavTransitioning.current
                            val rootTopBarBackdropEnabled = isRootTopBarScrolled ||
                                isInnerNavTransitioning ||
                                hasSettingsOverlay
                            val freezeTopBlur = {
                                isOuterNavTransitioning ||
                                    isInnerNavTransitioning ||
                                    hasSettingsOverlay
                            }
                            val canSampleRootTopBar = {
                                !isOuterNavTransitioning &&
                                    !isInnerNavTransitioning &&
                                    rootTopBarBackdropEnabled
                            }
                            when (page) {
                                SettingsSubPage.ROOT -> {
                                    val rootTopBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(colors.bgGroupedPrimary),
                                    ) {
                                        LazyColumn(
                                            state = listState,
                                            overscrollEffect = sheetOverscroll,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .liquidGlassSource(
                                                    backdrop = rootTopBarBackdrop,
                                                    enabled = rootTopBarBackdropEnabled,
                                                    freezeRecording = freezeTopBlur,
                                                    maxRecordHeightPxProvider = rootTopBarMaxRecordHeightProvider,
                                                )
                                                .nestedScroll(sheetPullToDismissConnection)
                                                .testTag("settings_center_list"),
                                            contentPadding = PaddingValues(
                                                start = SettingsSubPageMetrics.HorizontalPadding,
                                                end = SettingsSubPageMetrics.HorizontalPadding,
                                                top = 74.dp,
                                                bottom = navBottomPadding + SettingsSubPageMetrics.BottomClearanceExtra,
                                            ),
                                            verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
                                        ) {
                                            item(key = "settings_account") {
                                                SettingsMusicSources(
                                                    activeServer = activeServer,
                                                    activeRouteRuntime = activeRouteRuntime,
                                                    serverCount = serverCount,
                                                    onOpenServerManager = onOpenServerManager,
                                                    onSetBackgroundCatalogSyncEnabled = onSetBackgroundCatalogSyncEnabled,
                                                )
                                            }
                                            item(key = "settings_backup") { backup() }

                                            if (activeServer != null && activeServer.isLocalFolder) {
                                                item(key = "settings_local_scanner_${activeServer.id.value}") {
                                                    val hasEnabledFolders = remember(activeServer.primaryUrl) {
                                                        LocalFolderManifestCodec.enabledFolders(activeServer.primaryUrl).isNotEmpty()
                                                    }
                                                    LocalScannerSettingsSection(
                                                        canRescan = hasEnabledFolders && !isLocalScanning,
                                                        onRescan = onRescanActiveLocalFolder,
                                                    )
                                                }
                                            }

                                            // Appearance: Theme Mode, App Launcher Icon & Language
                                            item(key = "settings_appearance") {
                                                SettingsAppearanceSection(
                                                    themeMode = themeMode,
                                                    onSelectThemeMode = onSelectThemeMode,
                                                    resolvedAppLanguage = resolvedAppLanguage,
                                                    onSelectAppLanguage = resolvedOnSelectAppLanguage,
                                                    glassTier = glassTier,
                                                    onSelectGlassTier = onSelectGlassTier,
                                                    glassBlurStrength = glassBlurStrength,
                                                    onSetGlassBlurStrength = onSetGlassBlurStrength,
                                                    onOpenPersonalization = {
                                                        dragScope.launch { dragOffsetPx.snapTo(0f) }
                                                        subPageNavForward = true
                                                        activeSubPage = SettingsSubPage.CUSTOMIZATION
                                                    },
                                                )
                                            }

                                            item(key = "settings_custom_avatar") {
                                                avatarSection()
                                            }

                                            // Custom Font (TTF / OTF with system fallback for missing glyphs)
                                            item(key = "settings_custom_font") {
                                                fontSection()
                                            }

                                            item(key = "settings_network_quality") {
                                                NetworkQualitySection(
                                                    settings = playbackSettings,
                                                    onWifi = onUpdateWifiProfile,
                                                    onCellular = onUpdateCellularProfile,
                                                    onStreamingQualityCeiling = onUpdateStreamingQualityCeiling,
                                                )
                                            }
                                            item(key = "settings_hifi_output") {
                                                HifiOutputSection(
                                                    settings = playbackSettings,
                                                    onOutputBackend = onUpdateOutputBackendPreference,
                                                    onBufferProfile = onUpdateBufferProfile,
                                                    onDsdOutputMode = onUpdateDsdOutputMode,
                                                )
                                            }
                                            item(key = "settings_audio_engine") {
                                                PlaybackSettingsSection(
                                                    settings = playbackSettings,
                                                    onMode = onUpdateReplayGainMode,
                                                    onGain = onUpdateReplayGainPreAmpDb,
                                                    onCrossfade = onUpdateCrossfadeDurationSec,
                                                    onCrossfadeMode = onUpdateCrossfadeMode,
                                                    onDirectBypass = onDirectBypass,
                                                    onOpenHifiDsp = {
                                                        dragScope.launch { dragOffsetPx.snapTo(0f) }
                                                        subPageNavForward = true
                                                        activeSubPage = SettingsSubPage.HIFI_DSP
                                                    },
                                                )
                                            }

                                            // Lyrics
                                            item(key = "settings_lyrics") {
                                                SettingsLyricsSection(
                                                    lyricsPreferences = lyricsPreferences,
                                                    statusBarLyricsEnabled = playbackSettings.statusBarLyricsEnabled,
                                                    lockscreenLyricsEnabled = playbackSettings.lockscreenLyricsEnabled,
                                                    actions = lyricsActions,
                                                )
                                            }

                                            // Storage & Cache (animateHeight = false avoids competing with nested WeiloMochiListDisclosure)
                                            item(key = "settings_offline") {
                                                SettingsStorageAndCacheSection(
                                                    displayState = rememberSettingsStorageDisplayState(
                                                        activeServer, serverCount, playbackSettings, storageStats,
                                                        perSourceStorageStats, storageClearFeedbackState, otherCacheLimitMb, cacheRefreshPreset,
                                                    ),
                                                    clearFeedbackState = storageClearFeedbackState,
                                                    actions = resolvedStorageActions,
                                                )
                                            }

                                            // System Integration
                                            item(key = "settings_system_compat") {
                                                WeiloMochiListSection(header = stringResource(R.string.settings_section_system)) {
                                                    SettingsNavigationRow(
                                                        title = stringResource(R.string.settings_system_keepalive_title),
                                                        titleColor = colors.labelPrimary,
                                                        testTag = "settings_coloros_keepalive",
                                                        onClick = {
                                                            DebugEventRecorder.log("SETTINGS", "Open ColorOS keep-alive guide")
                                                            if (!ColorOsKeepAliveHelper.openBatteryKeepAliveSettings(context)) {
                                                                toastController.showInfo(
                                                                    context.getString(R.string.settings_system_keepalive_fallback_toast),
                                                                )
                                                            }
                                                        },
                                                    )
                                                    if (pluginDiagnostics.isAvailable) {
                                                        WeiloMochiListRow(
                                                            title = stringResource(R.string.plugin_diag_settings_row_title),
                                                            subtitle = stringResource(R.string.plugin_diag_settings_row_subtitle),
                                                            value = stringResource(R.string.plugin_diag_entries_count, allPluginLogCount),
                                                            chevron = true,
                                                            onClick = { showPluginDiagnosticsDialog = true },
                                                            modifier = Modifier.testTag("settings_export_plugin_logs"),
                                                        )
                                                    }
                                                }
                                            }

                                            // About
                                            item(key = "settings_about") {
                                                WeiloMochiListSection(header = stringResource(R.string.settings_section_about)) {
                                                    SettingsAboutUpdateRows(
                                                        checkStatus = updateCheckStatus,
                                                        onCheckForUpdatesManually = onCheckForUpdatesManually,
                                                        includePrereleaseUpdates = personalizationState.includePrereleaseUpdates,
                                                        onSetIncludePrereleaseUpdates = personalizationActions.onSetIncludePrereleaseUpdates,
                                                    )
                                                    SettingsNavigationRow(
                                                        title = stringResource(R.string.settings_about_licenses),
                                                        titleColor = colors.labelPrimary,
                                                        testTag = "settings_open_licenses",
                                                        onClick = onOpenLicenses,
                                                    )
                                                    WeiloMochiListRow(
                                                        title = stringResource(R.string.settings_about_version),
                                                        value = "v${BuildConfig.VERSION_NAME}",
                                                    )
                                                }
                                            }
                                        }

                                        // Top edge-free progressive scrim + iOS sheet grabber + floating Liquid Glass close button
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopCenter)
                                                .fillMaxWidth(),
                                        ) {
                                            AmTopProgressiveScrim(
                                                modifier = Modifier
                                                    .align(Alignment.TopCenter)
                                                    .fillMaxWidth()
                                                    .height(SettingsSubPageMetrics.SheetScrimHeight),
                                                baseColor = colors.bgGroupedPrimary,
                                                alphaProvider = rootTopBarBlurAlphaProvider,
                                                backdrop = rootTopBarBackdrop,
                                                enableProgressiveBlur = true,
                                                canSampleBackdrop = canSampleRootTopBar,
                                            )
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .pointerInput(Unit) {
                                                        detectVerticalDragGestures(
                                                            onDragEnd = {
                                                                if (dragOffsetPx.value >= dismissThresholdPx) {
                                                                    onBack()
                                                                } else {
                                                                    dragScope.launch {
                                                                        dragOffsetPx.animateTo(0f, AmMotion.SoftFadeSpring)
                                                                    }
                                                                }
                                                            },
                                                            onDragCancel = {
                                                                dragScope.launch {
                                                                    dragOffsetPx.animateTo(0f, AmMotion.SoftFadeSpring)
                                                                }
                                                            },
                                                            onVerticalDrag = { change, dragAmount ->
                                                                val next = (dragOffsetPx.value + dragAmount).coerceAtLeast(0f)
                                                                if (next > 0f || dragOffsetPx.value > 0f) {
                                                                    change.consume()
                                                                    dragScope.launch(start = CoroutineStart.UNDISPATCHED) { dragOffsetPx.snapTo(next) }
                                                                }
                                                            },
                                                        )
                                                    }
                                                    .padding(top = 8.dp, bottom = 10.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .width(36.dp)
                                                        .height(4.5.dp)
                                                        .clip(AmShapes.Capsule)
                                                        .background(colors.labelTertiary.copy(alpha = 0.45f), AmShapes.Capsule),
                                                )
                                                Spacer(modifier = Modifier.height(6.dp))
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(40.dp)
                                                        .padding(horizontal = 16.dp),
                                                ) {
                                                    Text(
                                                        text = stringResource(R.string.settings_title),
                                                        style = AmTheme.typography.navInlineTitle,
                                                        color = colors.labelPrimary,
                                                        modifier = Modifier.align(Alignment.Center),
                                                    )
                                                    val settingsCornerGlassSpec = remember(colors.isDark) {
                                                        resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
                                                    }
                                                    DetailCornerCircleButton(
                                                        onClick = onBack,
                                                        spec = settingsCornerGlassSpec,
                                                        backdrop = rootTopBarBackdrop,
                                                        contentDescription = stringResource(R.string.settings_done),
                                                        testTag = "settings_done_button",
                                                        size = 36.dp,
                                                        canSampleBackdrop = canSampleRootTopBar,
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
                                }

                                SettingsSubPage.HIFI_DSP -> {
                                    HifiDspSettingsPage(
                                        dspSettings = playbackSettings.dspSettings,
                                        directBypass = playbackSettings.directBypass,
                                        perDeviceProfilesEnabled = playbackSettings.perDeviceProfilesEnabled,
                                        perDeviceProfiles = playbackSettings.perDeviceProfiles,
                                        onDirectBypassChange = onDirectBypass,
                                        onUpdateDspSettings = onUpdateDspSettings,
                                        onSetPerDeviceProfilesEnabled = onSetPerDeviceProfilesEnabled,
                                        onUpdatePerDeviceProfile = onUpdatePerDeviceProfile,
                                        onBack = {
                                            subPageNavForward = false
                                            activeSubPage = SettingsSubPage.ROOT
                                        },
                                        onCloseSettings = onBack,
                                        listState = hifiDspListState,
                                    )
                                }

                                SettingsSubPage.CUSTOMIZATION -> {
                                    PersonalizationSettingsPage(
                                        swipeRightAction = personalizationState.swipeRightAction,
                                        swipeLeftAction = personalizationState.swipeLeftAction,
                                        onSelectSwipeRightAction = personalizationActions.onSelectSwipeRightAction,
                                        onSelectSwipeLeftAction = personalizationActions.onSelectSwipeLeftAction,
                                        homeSectionOrder = personalizationState.homeSectionOrder,
                                        hiddenHomeSections = personalizationState.hiddenHomeSections,
                                        onToggleHomeSection = personalizationActions.onToggleHomeSection,
                                        onSetHomeSectionOrder = personalizationActions.onSetHomeSectionOrder,
                                        onResetHomeSectionsToDefault = personalizationActions.onResetHomeSectionsToDefault,
                                        cloudQueueSyncEnabled = personalizationState.cloudQueueSyncEnabled,
                                        cloudQueueAutoResumeEnabled = personalizationState.cloudQueueAutoResumeEnabled,
                                        onSetCloudQueueSyncEnabled = personalizationActions.onSetCloudQueueSyncEnabled,
                                        onSetCloudQueueAutoResumeEnabled = personalizationActions.onSetCloudQueueAutoResumeEnabled,
                                        predictiveBackEnabled = personalizationState.predictiveBackEnabled,
                                        onSetPredictiveBackEnabled = personalizationActions.onSetPredictiveBackEnabled,
                                        pinnedBottomBarTabs = personalizationState.pinnedBottomBarTabs,
                                        onTogglePinnedBottomBarTab = personalizationActions.onTogglePinnedBottomBarTab,
                                        onSetPinnedBottomBarTabs = personalizationActions.onSetPinnedBottomBarTabs,
                                        onResetPinnedBottomBarTabs = personalizationActions.onResetPinnedBottomBarTabs,
                                        onBack = {
                                            subPageNavForward = false
                                            activeSubPage = SettingsSubPage.ROOT
                                        },
                                        onCloseSettings = onBack,
                                        listState = personalizationListState,
                                    )
                                }
                            }
                        }
                    }
                }
                SettingsRebuildCatalogIndexDialog(
                    showRebuildIndexConfirm = showRebuildIndexConfirm,
                    activeServer = activeServer,
                    onDismiss = { showRebuildIndexConfirm = false },
                    onRebuildCatalogIndex = onRebuildCatalogIndex,
                )
                if (pluginDiagnostics.isAvailable) {
                    val diagActions = buildList {
                        add(
                            weiloDialogAction(
                                label = stringResource(R.string.plugin_diag_dialog_share_action),
                                role = MochiDialogActionRole.Primary,
                                onClick = {
                                    showPluginDiagnosticsDialog = false
                                    dragScope.launch {
                                        val shareResult = runSuspendCatching {
                                            val fileName = pluginDiagnostics.suggestedDiagnosticFileName()
                                            val reportText = pluginDiagnostics.buildDiagnosticReport()
                                            withContext(Dispatchers.IO) {
                                                PluginDiagnosticLogExporter.writeShareFileAndCreateIntent(
                                                    context = context,
                                                    fileName = fileName,
                                                    reportText = reportText,
                                                    chooserTitle = diagShareChooserTitle,
                                                )
                                            }
                                        }
                                        shareResult.onSuccess { intent ->
                                            runSuspendCatching { context.startActivity(intent) }
                                                .onFailure { toastController.showError(diagShareFailedMsg) }
                                        }.onFailure {
                                            toastController.showError(diagShareFailedMsg)
                                        }
                                    }
                                },
                            ),
                        )
                        add(
                            weiloDialogAction(
                                label = stringResource(R.string.plugin_diag_dialog_save_action),
                                role = MochiDialogActionRole.Default,
                                onClick = {
                                    showPluginDiagnosticsDialog = false
                                    runCatching {
                                        exportAllPluginLogsLauncher.launch(
                                            pluginDiagnostics.suggestedDiagnosticFileName(),
                                        )
                                    }.onFailure {
                                        toastController.showError(diagExportFailedMsg)
                                    }
                                },
                            ),
                        )
                        if (allPluginLogCount > 0) {
                            add(
                                weiloDialogAction(
                                    label = stringResource(R.string.plugin_diag_clear_all_action),
                                    role = MochiDialogActionRole.Destructive,
                                    onClick = {
                                        showPluginDiagnosticsDialog = false
                                        dragScope.launch {
                                            pluginDiagnostics.clearDiagnosticLogs()
                                            allPluginLogCount = 0
                                            toastController.showInfo(diagClearedToastMsg)
                                        }
                                    },
                                ),
                            )
                        }
                        add(
                            weiloDialogAction(
                                label = stringResource(R.string.server_settings_cancel),
                                role = MochiDialogActionRole.Cancel,
                            ),
                        )
                    }
                    WeiloMochiDialog(
                        visible = showPluginDiagnosticsDialog,
                        onDismissRequest = { showPluginDiagnosticsDialog = false },
                        title = stringResource(R.string.plugin_diag_dialog_title),
                        message = stringResource(R.string.plugin_diag_dialog_message, allPluginLogCount),
                        actions = diagActions,
                        modifier = Modifier.testTag("settings_plugin_diagnostics_dialog"),
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsAboutUpdateRows(
    checkStatus: UpdateCheckStatus,
    onCheckForUpdatesManually: () -> Unit,
    includePrereleaseUpdates: Boolean,
    onSetIncludePrereleaseUpdates: (Boolean) -> Unit,
) {
    val colors = AmTheme.colors
    val isChecking = checkStatus is UpdateCheckStatus.Checking

    val valueText = when (checkStatus) {
        UpdateCheckStatus.Checking -> stringResource(R.string.update_status_checking)
        is UpdateCheckStatus.UpToDate -> stringResource(R.string.update_status_up_to_date)
        is UpdateCheckStatus.UpdateAvailable -> null
        UpdateCheckStatus.Idle,
        is UpdateCheckStatus.Failed,
        -> "v${BuildConfig.VERSION_NAME}"
    }

    val trailingContent: (@Composable () -> Unit)? = when (checkStatus) {
        UpdateCheckStatus.Checking -> {
            {
                WeiloMochiActivityIndicator(
                    size = 16.dp,
                    color = colors.brandPrimary,
                )
            }
        }

        is UpdateCheckStatus.UpdateAvailable -> {
            {
                MochiListStatusChip(
                    text = "v${checkStatus.release.version.rawNormalized}",
                    containerColor = colors.brandPrimary.copy(alpha = if (colors.isDark) 0.22f else 0.12f),
                    contentColor = colors.brandPrimary,
                    modifier = Modifier.testTag("settings_update_available_badge"),
                )
            }
        }

        else -> null
    }

    WeiloMochiListRow(
        title = stringResource(R.string.update_settings_check_title),
        value = valueText,
        trailing = trailingContent,
        chevron = !isChecking,
        enabled = !isChecking,
        onClick = {
            DebugEventRecorder.log("SETTINGS", "Manual check for updates")
            onCheckForUpdatesManually()
        },
        modifier = Modifier.testTag("settings_check_for_updates"),
    )

    SettingsToggleRow(
        title = stringResource(R.string.update_settings_receive_beta_title),
        subtitle = stringResource(R.string.update_settings_receive_beta_subtitle),
        checked = includePrereleaseUpdates,
        testTag = "settings_receive_beta_updates",
        onCheckedChange = { enabled ->
            DebugEventRecorder.log("SETTINGS", "IncludePrereleaseUpdates -> $enabled")
            onSetIncludePrereleaseUpdates(enabled)
        },
    )
}
