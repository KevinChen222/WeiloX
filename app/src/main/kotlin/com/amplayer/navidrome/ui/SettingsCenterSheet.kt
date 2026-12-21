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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.BuildConfig
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHost
import com.amplayer.navidrome.core.contextmenu.rememberAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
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
import com.amplayer.navidrome.data.AppLanguagePreference
import com.amplayer.navidrome.data.AppLocaleController
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.data.TrackSwipeAction
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot
import com.amplayer.navidrome.ui.local.ConfirmedLocalFolderRemoval
import com.amplayer.navidrome.ui.local.LocalScannerSettingsSection
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.plugin.PluginDiagnosticLogExporter
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.settings.ColorOsKeepAliveHelper
import com.amplayer.navidrome.ui.settings.HifiDspSettingsPage
import com.amplayer.navidrome.ui.settings.HifiOutputSection
import com.amplayer.navidrome.ui.settings.LocalSettingsPopoverBackdropTracker
import com.amplayer.navidrome.ui.settings.NetworkQualitySection
import com.amplayer.navidrome.ui.settings.PerSourceStorageUiState
import com.amplayer.navidrome.ui.settings.PersonalizationSettingsPage
import com.amplayer.navidrome.ui.settings.PlaybackSettingsSection
import com.amplayer.navidrome.ui.settings.SettingsPopoverBackdropTracker
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.rememberSettingsBackupSection
import com.amplayer.navidrome.update.AppUpdateViewModel
import com.amplayer.navidrome.update.UpdateCheckStatus
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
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
    onSetLyricsShowTranslation: (Boolean) -> Unit = {},
    onSetLyricsShowRomanization: (Boolean) -> Unit = {},
    onSetLyricsInactiveLineBlurEnabled: (Boolean) -> Unit = {},
    onSetLyricsKeepScreenOn: (Boolean) -> Unit = {},
    onSetLyricsEnableLrcLib: (Boolean) -> Unit = {},
    onSetLyricsEnableAmllTtmlDb: (Boolean) -> Unit = {},
    onSetOfflineMode: (Boolean) -> Unit = {},
    onSetStatusBarLyricsEnabled: (Boolean) -> Unit = {},
    onSetLockscreenLyricsEnabled: (Boolean) -> Unit = {},
    onOpenDownloads: () -> Unit = {},
    storageStats: StorageStatsSnapshot = StorageStatsSnapshot(),
    otherCacheLimitMb: Int = AppUiPrefsSnapshot.DEFAULT_OTHER_CACHE_LIMIT_MB,
    cacheRefreshPreset: CacheRefreshPreset = CacheRefreshPreset.STANDARD,
    onUpdateStreamCacheQuotaMb: (Int) -> Unit = {},
    onClearStreamCache: () -> Unit = {},
    onUpdateOtherCacheQuotaMb: (Int) -> Unit = {},
    onClearOtherCache: () -> Unit = {},
    onSelectCacheRefreshPreset: (CacheRefreshPreset) -> Unit = {},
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
    onRefreshStorageStats: () -> Unit = {},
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
    appLanguage: AppLanguagePreference? = null,
    onSelectAppLanguage: ((AppLanguagePreference) -> Unit)? = null,
    swipeRightAction: TrackSwipeAction? = null,
    swipeLeftAction: TrackSwipeAction? = null,
    onSelectSwipeRightAction: ((TrackSwipeAction) -> Unit)? = null,
    onSelectSwipeLeftAction: ((TrackSwipeAction) -> Unit)? = null,
    homeSectionOrder: ImmutableList<HomeSectionKey>? = null,
    hiddenHomeSections: ImmutableSet<HomeSectionKey>? = null,
    onToggleHomeSection: ((HomeSectionKey) -> Unit)? = null,
    onSetHomeSectionOrder: ((List<HomeSectionKey>) -> Unit)? = null,
    onResetHomeSectionsToDefault: (() -> Unit)? = null,
    cloudQueueSyncEnabled: Boolean? = null,
    cloudQueueAutoResumeEnabled: Boolean? = null,
    onSetCloudQueueSyncEnabled: ((Boolean) -> Unit)? = null,
    onSetCloudQueueAutoResumeEnabled: ((Boolean) -> Unit)? = null,
    predictiveBackEnabled: Boolean? = null,
    onSetPredictiveBackEnabled: ((Boolean) -> Unit)? = null,
    pinnedBottomBarTabs: ImmutableList<AmTabDestination>? = null,
    onTogglePinnedBottomBarTab: ((AmTabDestination) -> Unit)? = null,
    onSetPinnedBottomBarTabs: ((List<AmTabDestination>) -> Unit)? = null,
    onResetPinnedBottomBarTabs: (() -> Unit)? = null,
    includePrereleaseUpdates: Boolean? = null,
    onSetIncludePrereleaseUpdates: ((Boolean) -> Unit)? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    // G2 continuous top-corner clip backed by MochiContinuity convex fast path.
    val sheetShape = AmHardwareShapes.SheetTop
    val viewModelStoreOwner = LocalViewModelStoreOwner.current
    val perSourceStorageViewModel: UiSettingsViewModel? = if (viewModelStoreOwner is GeneratedComponentManagerHolder) {
        viewModel()
    } else {
        null
    }
    val pluginSourceViewModel: PluginSourceViewModel? = if (viewModelStoreOwner is GeneratedComponentManagerHolder) {
        viewModel()
    } else {
        null
    }
    var showPluginDiagnosticsDialog by remember { mutableStateOf(false) }
    var allPluginLogCount by remember { mutableIntStateOf(0) }
    val diagShareChooserTitle = stringResource(R.string.plugin_diag_share_chooser_title)
    val diagExportSuccessMsg = stringResource(R.string.plugin_diag_export_success)
    val diagExportFailedMsg = stringResource(R.string.plugin_diag_export_failed)
    val diagShareFailedMsg = stringResource(R.string.plugin_diag_share_failed)
    val diagClearedToastMsg = stringResource(R.string.plugin_diag_cleared_toast)
    LaunchedEffect(pluginSourceViewModel, showPluginDiagnosticsDialog) {
        if (pluginSourceViewModel != null && pluginSourceViewModel.isPluginRuntimeAvailable) {
            allPluginLogCount = pluginSourceViewModel.getDiagnosticLogCount(pluginId = null)
        }
    }
    val vmAppLanguage = perSourceStorageViewModel?.appLanguage?.collectAsStateWithLifecycle()?.value
    val resolvedAppLanguage = appLanguage
        ?: vmAppLanguage
        ?: remember(context) { AppLocaleController.readCurrentLanguagePreference(context) }
    val resolvedOnSelectAppLanguage: (AppLanguagePreference) -> Unit = onSelectAppLanguage ?: { next ->
        DebugEventRecorder.log("SETTINGS", "AppLanguage -> ${next.wireKey}")
        if (perSourceStorageViewModel != null) {
            perSourceStorageViewModel.setAppLanguage(next)
        } else {
            AppLocaleController.applyLanguage(context, next)
        }
    }
    val perSourceStats = perSourceStorageViewModel?.perSourceStorageStats?.collectAsStateWithLifecycle()?.value
        ?: PerSourceStorageUiState()
    val storageClearFeedbackState = remember { SettingsStorageClearFeedbackState() }
    LaunchedEffect(perSourceStorageViewModel) {
        perSourceStorageViewModel?.clearScopedStorageFeedback()
    }
    LaunchedEffect(perSourceStorageViewModel, storageStats.statsGeneration, activeServer?.id) {
        perSourceStorageViewModel?.refreshPerSourceStorageStats()
    }
    val vmSwipeRightAction = perSourceStorageViewModel?.swipeRightAction?.collectAsStateWithLifecycle()?.value
    val vmSwipeLeftAction = perSourceStorageViewModel?.swipeLeftAction?.collectAsStateWithLifecycle()?.value
    val resolvedSwipeRightAction = swipeRightAction ?: vmSwipeRightAction ?: TrackSwipeAction.DefaultRight
    val resolvedSwipeLeftAction = swipeLeftAction ?: vmSwipeLeftAction ?: TrackSwipeAction.DefaultLeft
    val resolvedOnSelectSwipeRightAction: (TrackSwipeAction) -> Unit = onSelectSwipeRightAction ?: { next ->
        perSourceStorageViewModel?.setSwipeRightAction(next)
    }
    val resolvedOnSelectSwipeLeftAction: (TrackSwipeAction) -> Unit = onSelectSwipeLeftAction ?: { next ->
        perSourceStorageViewModel?.setSwipeLeftAction(next)
    }
    val vmHomeSectionOrder = perSourceStorageViewModel?.homeSectionOrder?.collectAsStateWithLifecycle()?.value
    val vmHiddenHomeSections = perSourceStorageViewModel?.hiddenHomeSections?.collectAsStateWithLifecycle()?.value
    val vmCloudQueueSyncEnabled = perSourceStorageViewModel?.cloudQueueSyncEnabled?.collectAsStateWithLifecycle()?.value
    val vmCloudQueueAutoResumeEnabled = perSourceStorageViewModel?.cloudQueueAutoResumeEnabled?.collectAsStateWithLifecycle()?.value
    val vmPredictiveBackEnabled = perSourceStorageViewModel?.predictiveBackEnabled?.collectAsStateWithLifecycle()?.value
    val vmPinnedBottomBarTabs = perSourceStorageViewModel?.pinnedBottomBarTabs?.collectAsStateWithLifecycle()?.value
    val vmIncludePrereleaseUpdates = perSourceStorageViewModel?.includePrereleaseUpdates?.collectAsStateWithLifecycle()?.value
    val resolvedHomeSectionOrder = homeSectionOrder ?: vmHomeSectionOrder ?: HomeSectionKey.DefaultOrder
    val resolvedHiddenHomeSections = hiddenHomeSections ?: vmHiddenHomeSections ?: HomeSectionKey.DefaultHidden
    val resolvedOnToggleHomeSection: (HomeSectionKey) -> Unit = onToggleHomeSection ?: { key ->
        perSourceStorageViewModel?.toggleHomeSection(key)
    }
    val resolvedOnSetHomeSectionOrder: (List<HomeSectionKey>) -> Unit = onSetHomeSectionOrder ?: { order ->
        perSourceStorageViewModel?.setHomeSectionOrder(order)
    }
    val resolvedOnResetHomeSections: () -> Unit = onResetHomeSectionsToDefault ?: {
        perSourceStorageViewModel?.resetHomeSectionsToDefault()
    }
    val resolvedCloudQueueSyncEnabled = cloudQueueSyncEnabled
        ?: vmCloudQueueSyncEnabled
        ?: AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_SYNC_ENABLED
    val resolvedCloudQueueAutoResumeEnabled = cloudQueueAutoResumeEnabled
        ?: vmCloudQueueAutoResumeEnabled
        ?: AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_AUTO_RESUME_ENABLED
    val resolvedOnSetCloudQueueSyncEnabled: (Boolean) -> Unit = onSetCloudQueueSyncEnabled ?: { enabled ->
        perSourceStorageViewModel?.setCloudQueueSyncEnabled(enabled)
    }
    val resolvedOnSetCloudQueueAutoResumeEnabled: (Boolean) -> Unit = onSetCloudQueueAutoResumeEnabled ?: { enabled ->
        perSourceStorageViewModel?.setCloudQueueAutoResumeEnabled(enabled)
    }
    val resolvedPredictiveBackEnabled = predictiveBackEnabled
        ?: vmPredictiveBackEnabled
        ?: AppUiPrefsSnapshot.DEFAULT_PREDICTIVE_BACK_ENABLED
    val resolvedOnSetPredictiveBackEnabled: (Boolean) -> Unit = onSetPredictiveBackEnabled ?: { enabled ->
        perSourceStorageViewModel?.setPredictiveBackEnabled(enabled)
    }
    val resolvedPinnedBottomBarTabs = pinnedBottomBarTabs ?: vmPinnedBottomBarTabs ?: persistentListOf()
    val resolvedOnTogglePinnedBottomBarTab: (AmTabDestination) -> Unit = onTogglePinnedBottomBarTab ?: { tab ->
        perSourceStorageViewModel?.togglePinnedBottomBarTab(tab)
    }
    val resolvedOnSetPinnedBottomBarTabs: (List<AmTabDestination>) -> Unit = onSetPinnedBottomBarTabs ?: { tabs ->
        perSourceStorageViewModel?.setPinnedBottomBarTabs(tabs)
    }
    val resolvedOnResetPinnedBottomBarTabs: () -> Unit = onResetPinnedBottomBarTabs ?: {
        perSourceStorageViewModel?.resetPinnedBottomBarTabs()
    }
    val resolvedIncludePrereleaseUpdates = includePrereleaseUpdates
        ?: vmIncludePrereleaseUpdates
        ?: AppUiPrefsSnapshot.DEFAULT_INCLUDE_PRERELEASE_UPDATES
    val resolvedOnSetIncludePrereleaseUpdates: (Boolean) -> Unit = onSetIncludePrereleaseUpdates ?: { enabled ->
        perSourceStorageViewModel?.setIncludePrereleaseUpdates(enabled)
    }
    var activeSubPage by rememberSaveable { mutableStateOf(SettingsSubPage.ROOT) }
    var subPageNavForward by remember { mutableStateOf(true) }
    val hifiDspListState = rememberLazyListState()
    val personalizationListState = rememberLazyListState()
    var showRebuildIndexConfirm by remember { mutableStateOf(false) }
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
        val vm = pluginSourceViewModel ?: return@rememberLauncherForActivityResult
        if (targetUri == null) return@rememberLauncherForActivityResult
        dragScope.launch {
            val writeResult = runSuspendCatching {
                val reportText = vm.buildDiagnosticReport(pluginId = null)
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
                                                    onSetLyricsShowTranslation = onSetLyricsShowTranslation,
                                                    onSetLyricsShowRomanization = onSetLyricsShowRomanization,
                                                    onSetLyricsInactiveLineBlurEnabled = onSetLyricsInactiveLineBlurEnabled,
                                                    onSetLyricsKeepScreenOn = onSetLyricsKeepScreenOn,
                                                    onSetStatusBarLyricsEnabled = onSetStatusBarLyricsEnabled,
                                                    onSetLockscreenLyricsEnabled = onSetLockscreenLyricsEnabled,
                                                    onSetLyricsEnableLrcLib = onSetLyricsEnableLrcLib,
                                                    onSetLyricsEnableAmllTtmlDb = onSetLyricsEnableAmllTtmlDb,
                                                )
                                            }

                                            // Storage & Cache (animateHeight = false avoids competing with nested WeiloMochiListDisclosure)
                                            item(key = "settings_offline") {
                                                SettingsStorageAndCacheSection(
                                                    activeServer = activeServer,
                                                    serverCount = serverCount,
                                                    playbackSettings = playbackSettings,
                                                    storageStats = storageStats,
                                                    perSourceStats = perSourceStats,
                                                    perSourceStorageViewModel = perSourceStorageViewModel,
                                                    clearFeedbackState = storageClearFeedbackState,
                                                    otherCacheLimitMb = otherCacheLimitMb,
                                                    cacheRefreshPreset = cacheRefreshPreset,
                                                    onSetOfflineMode = onSetOfflineMode,
                                                    onUpdateStreamCacheQuotaMb = onUpdateStreamCacheQuotaMb,
                                                    onClearStreamCache = onClearStreamCache,
                                                    onUpdateOtherCacheQuotaMb = onUpdateOtherCacheQuotaMb,
                                                    onClearOtherCache = onClearOtherCache,
                                                    onSelectCacheRefreshPreset = onSelectCacheRefreshPreset,
                                                    onRefreshStorageStats = onRefreshStorageStats,
                                                    onOpenDownloads = onOpenDownloads,
                                                    onRequestRebuildIndex = { showRebuildIndexConfirm = true },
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
                                                    if (pluginSourceViewModel?.isPluginRuntimeAvailable == true) {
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
                                                        includePrereleaseUpdates = resolvedIncludePrereleaseUpdates,
                                                        onSetIncludePrereleaseUpdates = resolvedOnSetIncludePrereleaseUpdates,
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
                                        swipeRightAction = resolvedSwipeRightAction,
                                        swipeLeftAction = resolvedSwipeLeftAction,
                                        onSelectSwipeRightAction = resolvedOnSelectSwipeRightAction,
                                        onSelectSwipeLeftAction = resolvedOnSelectSwipeLeftAction,
                                        homeSectionOrder = resolvedHomeSectionOrder,
                                        hiddenHomeSections = resolvedHiddenHomeSections,
                                        onToggleHomeSection = resolvedOnToggleHomeSection,
                                        onSetHomeSectionOrder = resolvedOnSetHomeSectionOrder,
                                        onResetHomeSectionsToDefault = resolvedOnResetHomeSections,
                                        cloudQueueSyncEnabled = resolvedCloudQueueSyncEnabled,
                                        cloudQueueAutoResumeEnabled = resolvedCloudQueueAutoResumeEnabled,
                                        onSetCloudQueueSyncEnabled = resolvedOnSetCloudQueueSyncEnabled,
                                        onSetCloudQueueAutoResumeEnabled = resolvedOnSetCloudQueueAutoResumeEnabled,
                                        predictiveBackEnabled = resolvedPredictiveBackEnabled,
                                        onSetPredictiveBackEnabled = resolvedOnSetPredictiveBackEnabled,
                                        pinnedBottomBarTabs = resolvedPinnedBottomBarTabs,
                                        onTogglePinnedBottomBarTab = resolvedOnTogglePinnedBottomBarTab,
                                        onSetPinnedBottomBarTabs = resolvedOnSetPinnedBottomBarTabs,
                                        onResetPinnedBottomBarTabs = resolvedOnResetPinnedBottomBarTabs,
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
                if (pluginSourceViewModel?.isPluginRuntimeAvailable == true) {
                    val diagActions = buildList {
                        add(
                            weiloDialogAction(
                                label = stringResource(R.string.plugin_diag_dialog_share_action),
                                role = MochiDialogActionRole.Primary,
                                onClick = {
                                    showPluginDiagnosticsDialog = false
                                    dragScope.launch {
                                        val shareResult = runSuspendCatching {
                                            val fileName = pluginSourceViewModel.suggestedDiagnosticFileName(pluginId = null)
                                            val reportText = pluginSourceViewModel.buildDiagnosticReport(pluginId = null)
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
                                            pluginSourceViewModel.suggestedDiagnosticFileName(pluginId = null),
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
                                            pluginSourceViewModel.clearDiagnosticLogs(pluginId = null)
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
    includePrereleaseUpdates: Boolean,
    onSetIncludePrereleaseUpdates: (Boolean) -> Unit,
) {
    val colors = AmTheme.colors
    val viewModelStoreOwner = LocalViewModelStoreOwner.current
    val appUpdateViewModel: AppUpdateViewModel? = if (viewModelStoreOwner is GeneratedComponentManagerHolder) {
        viewModel()
    } else {
        null
    }
    val updateUiState = appUpdateViewModel?.uiState?.collectAsStateWithLifecycle()?.value
    val checkStatus = updateUiState?.checkStatus ?: UpdateCheckStatus.Idle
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
            appUpdateViewModel?.checkForUpdatesManually()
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
