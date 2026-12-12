package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.R
import dagger.hilt.internal.GeneratedComponentManagerHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.BuildConfig
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHost
import com.amplayer.navidrome.core.contextmenu.rememberAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloThemeRevealState
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSelectFrame
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.triggerWeiloThemeChange
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiMiniature
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.list.MochiListColors
import ui.feice.mochi.list.MochiListSectionHeader
import ui.feice.mochi.shape.MochiCapsule
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.utils.MochiPrerendered
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmOledBlackColors
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CacheRefreshPreset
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
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot
import com.amplayer.navidrome.ui.local.ConfirmedLocalFolderRemoval
import com.amplayer.navidrome.ui.local.LocalScannerSettingsSection
import com.amplayer.navidrome.ui.server.extractReadableHost
import com.amplayer.navidrome.ui.server.resolveActiveEndpoint
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.settings.AudioCacheBreakdownExpandable
import com.amplayer.navidrome.ui.settings.HifiDspSettingsPage
import com.amplayer.navidrome.ui.settings.HifiOutputSection
import com.amplayer.navidrome.ui.settings.LocalSettingsPopoverBackdropTracker
import com.amplayer.navidrome.ui.settings.NetworkQualitySection
import com.amplayer.navidrome.ui.settings.OtherCacheBreakdownExpandable
import com.amplayer.navidrome.ui.settings.PerSourceStorageUiState
import com.amplayer.navidrome.ui.settings.PlaybackSettingsSection
import com.amplayer.navidrome.ui.settings.SettingsCacheQuotaBlock
import com.amplayer.navidrome.ui.settings.SettingsCacheRefreshPolicyBlock
import com.amplayer.navidrome.ui.settings.SettingsLiquidOptionMenuRow
import com.amplayer.navidrome.ui.settings.SettingsPopoverBackdropTracker
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.audioCachePresets
import com.amplayer.navidrome.ui.settings.cacheUsageLabel
import com.amplayer.navidrome.ui.settings.otherCachePresets
import com.amplayer.navidrome.ui.settings.rememberSettingsBackupSection
import com.amplayer.navidrome.ui.settings.themeModeLabelRes
import com.amplayer.navidrome.ui.settings.AppLauncherIconSelector
import com.amplayer.navidrome.ui.settings.ColorOsKeepAliveHelper
import com.amplayer.navidrome.ui.settings.LauncherIconSwitcher
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

private enum class SettingsSubPage {
    ROOT,
    HIFI_DSP,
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
    fontSection: @Composable () -> Unit,
    onUpdateWifiProfile: (TranscodeProfile) -> Unit,
    onUpdateCellularProfile: (TranscodeProfile) -> Unit,
    onUpdateStreamingQualityCeiling: (AudioQualityTier) -> Unit = {},
    onUpdateReplayGainMode: (ReplayGainMode) -> Unit,
    onUpdateReplayGainPreAmpDb: (Double) -> Unit,
    onUpdateCrossfadeDurationSec: (Int) -> Unit,
    onSetLyricsShowTranslation: (Boolean) -> Unit = {},
    onSetLyricsShowRomanization: (Boolean) -> Unit = {},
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
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    val themeRevealState = LocalWeiloThemeRevealState.current
    val systemInDarkTheme = isSystemInDarkTheme()
    val reduceMotion = mochiReduceMotion()
    // Hardware RoundedCornerShape fast path avoids 1440x3000 SW Path Mask rasterization per scroll frame.
    val sheetShape = AmHardwareShapes.SheetTop
    val viewModelStoreOwner = LocalViewModelStoreOwner.current
    val perSourceStorageViewModel: UiSettingsViewModel? = if (viewModelStoreOwner is GeneratedComponentManagerHolder) {
        viewModel()
    } else {
        null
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
    var lastStreamClearWasScoped by remember { mutableStateOf(false) }
    var lastOtherClearWasScoped by remember { mutableStateOf(false) }
    var lastGlobalOtherSnapshotFreedBytes by remember { mutableStateOf(0L) }
    LaunchedEffect(perSourceStorageViewModel) {
        perSourceStorageViewModel?.clearScopedStorageFeedback()
    }
    LaunchedEffect(perSourceStorageViewModel, storageStats.statsGeneration, activeServer?.id) {
        perSourceStorageViewModel?.refreshPerSourceStorageStats()
    }
    var activeSubPage by rememberSaveable { mutableStateOf(SettingsSubPage.ROOT) }
    var subPageNavForward by remember { mutableStateOf(true) }
    val hifiDspListState = rememberLazyListState()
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
                        val freezeTopBlur = {
                            isOuterNavTransitioning ||
                                isInnerNavTransitioning ||
                                hasSettingsOverlay
                        }
                        val rootTopBarBackdropEnabled = isRootTopBarScrolled ||
                            isInnerNavTransitioning ||
                            hasSettingsOverlay
                        when (page) {
                            SettingsSubPage.ROOT -> {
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
                val followSystemLanguageLabel = stringResource(R.string.settings_language_follow_system)
                val zhCnLanguageLabel = stringResource(R.string.settings_language_zh_cn)
                val enLanguageLabel = stringResource(R.string.settings_language_en)
                WeiloMochiListSection(header = stringResource(R.string.settings_section_appearance)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_theme_status")
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        ThemeModeMiniatureSelector(
                            selectedMode = themeMode,
                            onSelectMode = { next, origin ->
                                DebugEventRecorder.log("SETTINGS", "ThemeMode -> ${next.name}")
                                triggerWeiloThemeChange(
                                    revealState = themeRevealState,
                                    fromMode = themeMode,
                                    toMode = next,
                                    systemIsDark = systemInDarkTheme,
                                    reduceMotion = reduceMotion,
                                    origin = origin,
                                ) {
                                    onSelectThemeMode(next)
                                }
                            },
                        )
                    }

                    var activeLauncherIcon by remember(context) {
                        mutableStateOf(LauncherIconSwitcher.currentIcon(context))
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        AppLauncherIconSelector(
                            selectedIcon = activeLauncherIcon,
                            onSelectIcon = { nextIcon ->
                                if (LauncherIconSwitcher.applyIcon(context, nextIcon)) {
                                    activeLauncherIcon = nextIcon
                                    DebugEventRecorder.log("SETTINGS", "LauncherIcon -> ${nextIcon.name}")
                                    toastController.showSuccess(
                                        title = context.getString(
                                            R.string.settings_app_icon_switched_title,
                                            nextIcon.displayLabel,
                                        ),
                                        subtitle = context.getString(R.string.settings_app_icon_switched_subtitle),
                                    )
                                } else {
                                    toastController.showError(
                                        context.getString(R.string.settings_app_icon_switch_failed),
                                    )
                                }
                            },
                        )
                    }

                    SettingsLiquidOptionMenuRow(
                        title = stringResource(R.string.settings_language_title),
                        options = AppLanguagePreference.entries,
                        current = resolvedAppLanguage,
                        label = { pref ->
                            when (pref) {
                                AppLanguagePreference.SYSTEM -> followSystemLanguageLabel
                                AppLanguagePreference.ZH_CN -> zhCnLanguageLabel
                                AppLanguagePreference.EN -> enLanguageLabel
                            }
                        },
                        onSelect = resolvedOnSelectAppLanguage,
                        rowTestTag = "settings_app_language",
                        triggerTestTag = "settings_app_language_trigger",
                        optionTestTag = { "settings_app_language_${it.wireKey}" },
                        anchorId = "settings_app_language",
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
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
                WeiloMochiListSection(header = stringResource(R.string.settings_section_lyrics)) {
                    SettingsToggleRow(
                        title = stringResource(R.string.settings_lyrics_translation),
                        checked = lyricsPreferences.showTranslation,
                        testTag = "settings_lyrics_show_translation",
                        onCheckedChange = onSetLyricsShowTranslation,
                    )
                    SettingsToggleRow(
                        title = stringResource(R.string.settings_lyrics_romanization),
                        checked = lyricsPreferences.showRomanization,
                        testTag = "settings_lyrics_show_romanization",
                        onCheckedChange = onSetLyricsShowRomanization,
                    )
                    SettingsToggleRow(
                        title = stringResource(R.string.settings_lyrics_statusbar_title),
                        subtitle = stringResource(R.string.settings_lyrics_statusbar_subtitle),
                        checked = playbackSettings.statusBarLyricsEnabled,
                        testTag = "settings_statusbar_lyrics_switch",
                        onCheckedChange = {
                            DebugEventRecorder.log("SETTINGS", "StatusBarLyrics -> $it")
                            onSetStatusBarLyricsEnabled(it)
                        },
                    )
                    SettingsToggleRow(
                        title = stringResource(R.string.settings_lyrics_lockscreen_title),
                        subtitle = stringResource(R.string.settings_lyrics_lockscreen_subtitle),
                        checked = playbackSettings.lockscreenLyricsEnabled,
                        testTag = "settings_lockscreen_lyrics_switch",
                        onCheckedChange = {
                            DebugEventRecorder.log("SETTINGS", "LockscreenLyrics -> $it")
                            onSetLockscreenLyricsEnabled(it)
                        },
                    )
                    SettingsToggleRow(
                        title = stringResource(R.string.settings_lyrics_lrclib),
                        checked = lyricsPreferences.enableLrcLib,
                        testTag = "settings_lyrics_enable_lrclib",
                        onCheckedChange = onSetLyricsEnableLrcLib,
                    )
                    SettingsToggleRow(
                        title = stringResource(R.string.settings_lyrics_amll),
                        checked = lyricsPreferences.enableAmllTtmlDb,
                        testTag = "settings_lyrics_enable_amll",
                        onCheckedChange = onSetLyricsEnableAmllTtmlDb,
                    )
                }
            }

            // Storage & Cache (animateHeight = false avoids competing with nested WeiloMochiListDisclosure)
            item(key = "settings_offline") {
                val effectiveSourceCount = maxOf(serverCount, perSourceStats.totalConfiguredSourceCount)
                val activeSourceName = activeServer?.name?.takeIf { it.isNotBlank() } ?: perSourceStats.activeSourceName
                val activeSourceId = activeServer?.id ?: perSourceStats.activeSourceId
                val displayStreamBytes = if (perSourceStats.generation > 0L) {
                    perSourceStats.totalStreamCacheBytes
                } else {
                    storageStats.streamCacheBytes
                }
                val displayOtherBytes = storageStats.otherCacheBytes + perSourceStats.totalPluginSnapshotBytes
                val offlineSubtitle = if (activeServer?.isPlugin == true) {
                    stringResource(R.string.storage_offline_subtitle_plugin)
                } else {
                    stringResource(R.string.storage_offline_subtitle_default)
                }
                val otherSummarySuffix = stringResource(R.string.storage_other_summary_suffix)
                val activeStreamBytes = if (activeSourceId != null) {
                    perSourceStats.streamUsageBySource.firstOrNull { it.serverId == activeSourceId }?.bytes ?: 0L
                } else {
                    0L
                }
                val activeOtherBytes = if (activeSourceId != null) {
                    perSourceStats.otherUsageBySource.firstOrNull { it.serverId == activeSourceId }?.bytes ?: 0L
                } else {
                    0L
                }

                WeiloMochiListSection(
                    header = stringResource(R.string.settings_section_storage_cache),
                    animateHeight = false,
                ) {
                    SettingsToggleRow(
                        title = stringResource(R.string.settings_storage_offline_mode),
                        subtitle = offlineSubtitle,
                        checked = playbackSettings.offlineMode,
                        testTag = "settings_offline_mode_switch",
                        onCheckedChange = {
                            DebugEventRecorder.log("SETTINGS", "OfflineMode -> $it")
                            onSetOfflineMode(it)
                        },
                    )
                    SettingsCacheQuotaBlock(
                        title = stringResource(R.string.settings_storage_audio_cache_limit),
                        cacheDisplayName = stringResource(R.string.settings_storage_audio_cache_label),
                        usedBytes = displayStreamBytes,
                        selectedQuotaMb = playbackSettings.cacheSizeLimitMb,
                        presets = audioCachePresets,
                        blockTestTag = "setting_audio_cache_quota",
                        clearTestTag = "setting_audio_cache_clear",
                        isClearing = storageStats.isClearingStreamCache || perSourceStats.isClearingStreamForSource,
                        lastFreedBytes = if (lastStreamClearWasScoped) {
                            perSourceStats.lastScopedStreamFreedBytes
                        } else {
                            storageStats.lastStreamCacheFreedBytes
                        },
                        lastFreedScopeLabel = if (lastStreamClearWasScoped) {
                            perSourceStats.lastScopedStreamSourceName
                        } else {
                            null
                        },
                        activeSourceName = activeSourceName,
                        activeSourceUsedBytes = activeStreamBytes,
                        totalSourceCount = effectiveSourceCount,
                        sourcesWithCacheCount = perSourceStats.streamUsageBySource.size,
                        onSelectQuotaMb = { quotaMb ->
                            DebugEventRecorder.log("SETTINGS", "AudioCacheQuotaMb -> $quotaMb")
                            onUpdateStreamCacheQuotaMb(quotaMb)
                        },
                        onClearCurrentSource = if (activeSourceId != null && perSourceStorageViewModel != null) {
                            {
                                DebugEventRecorder.log("SETTINGS", "ClearAudioCacheForServer(${activeSourceId.value})")
                                lastStreamClearWasScoped = true
                                perSourceStorageViewModel.clearStreamCacheForServer(
                                    serverId = activeSourceId,
                                    displayName = activeSourceName,
                                    onCompleted = onRefreshStorageStats,
                                )
                            }
                        } else {
                            null
                        },
                        onClear = {
                            DebugEventRecorder.log("SETTINGS", "ClearAudioCache")
                            lastStreamClearWasScoped = false
                            onClearStreamCache()
                        },
                    )
                    AudioCacheBreakdownExpandable(
                        perSourceUsage = perSourceStats.streamUsageBySource,
                    )
                    SettingsCacheQuotaBlock(
                        title = stringResource(R.string.settings_storage_other_cache_limit),
                        cacheDisplayName = stringResource(R.string.settings_storage_other_cache_label),
                        usedBytes = displayOtherBytes,
                        selectedQuotaMb = otherCacheLimitMb,
                        presets = otherCachePresets,
                        blockTestTag = "setting_other_cache_quota",
                        clearTestTag = "setting_other_cache_clear",
                        isClearing = storageStats.isClearingOtherCache || perSourceStats.isClearingOtherForSource,
                        lastFreedBytes = if (lastOtherClearWasScoped) {
                            perSourceStats.lastScopedOtherFreedBytes
                        } else {
                            storageStats.lastOtherCacheFreedBytes?.let { it + lastGlobalOtherSnapshotFreedBytes }
                        },
                        lastFreedScopeLabel = if (lastOtherClearWasScoped) {
                            perSourceStats.lastScopedOtherSourceName
                        } else {
                            null
                        },
                        usageSummarySuffix = otherSummarySuffix,
                        activeSourceName = activeSourceName,
                        activeSourceUsedBytes = activeOtherBytes,
                        totalSourceCount = effectiveSourceCount,
                        sourcesWithCacheCount = perSourceStats.otherUsageBySource.size,
                        onSelectQuotaMb = { quotaMb ->
                            DebugEventRecorder.log("SETTINGS", "OtherCacheQuotaMb -> $quotaMb")
                            onUpdateOtherCacheQuotaMb(quotaMb)
                        },
                        onClearCurrentSource = if (activeSourceId != null && perSourceStorageViewModel != null) {
                            {
                                DebugEventRecorder.log("SETTINGS", "ClearOtherCacheForServer(${activeSourceId.value})")
                                lastOtherClearWasScoped = true
                                perSourceStorageViewModel.clearOtherCacheForServer(
                                    serverId = activeSourceId,
                                    displayName = activeSourceName,
                                    onCompleted = onRefreshStorageStats,
                                )
                            }
                        } else {
                            null
                        },
                        onClear = {
                            DebugEventRecorder.log("SETTINGS", "ClearOtherCache")
                            lastOtherClearWasScoped = false
                            lastGlobalOtherSnapshotFreedBytes = perSourceStats.totalPluginSnapshotBytes
                            perSourceStorageViewModel?.clearAllPluginSnapshotCache()
                            onClearOtherCache()
                        },
                    )
                    OtherCacheBreakdownExpandable(
                        breakdown = storageStats.otherCacheBreakdown,
                        offlineDownloadsBytes = storageStats.offlineDownloadsBytes,
                        pluginSnapshotBytes = perSourceStats.totalPluginSnapshotBytes,
                        perSourceUsage = perSourceStats.otherUsageBySource,
                    )
                    SettingsCacheRefreshPolicyBlock(
                        selectedPreset = cacheRefreshPreset,
                        onSelectPreset = { preset ->
                            DebugEventRecorder.log("SETTINGS", "CacheRefreshPreset -> ${preset.name}")
                            onSelectCacheRefreshPreset(preset)
                        },
                    )
                    SettingsNavigationRow(
                        title = stringResource(R.string.settings_storage_manage_downloads),
                        titleColor = colors.brandText,
                        trailingText = stringResource(
                            R.string.settings_storage_used_value,
                            cacheUsageLabel(storageStats.offlineDownloadsBytes),
                        ),
                        testTag = "settings_open_downloads",
                        onClick = onOpenDownloads,
                    )
                    if (activeServer != null && activeServer.isSubsonic) {
                        SettingsNavigationRow(
                            title = stringResource(R.string.settings_storage_rebuild_index_title),
                            titleColor = colors.labelPrimary,
                            testTag = "settings_rebuild_catalog_index",
                            onClick = { showRebuildIndexConfirm = true },
                        )
                    }
                }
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
                }
            }

            // About
            item(key = "settings_about") {
                WeiloMochiListSection(header = stringResource(R.string.settings_section_about)) {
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
                            },
                    ) {
                        AmTopProgressiveScrim(
                            modifier = Modifier.matchParentSize(),
                            baseColor = colors.bgGroupedPrimary,
                            alphaProvider = rootTopBarBlurAlphaProvider,
                            backdrop = rootTopBarBackdrop,
                            enableProgressiveBlur = true,
                            canSampleBackdrop = { !freezeTopBlur() && rootTopBarBackdropEnabled },
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp, bottom = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(36.dp)
                                    .height(4.5.dp)
                                    .clip(CircleShape)
                                    .background(colors.labelTertiary.copy(alpha = 0.45f), CircleShape),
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
                                LiquidGlassCircleButton(
                                    onClick = onBack,
                                    contentDescription = stringResource(R.string.settings_done),
                                    size = 36.dp,
                                    style = LiquidGlassStyle.CLEAR,
                                    backdrop = rootTopBarBackdrop,
                                    canSampleBackdrop = { !freezeTopBlur() && rootTopBarBackdropEnabled },
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .testTag("settings_done_button"),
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
                        }
                    }
                }
            }
            val rebuildDialogVisible = showRebuildIndexConfirm && activeServer != null && activeServer.isSubsonic
            var lastRebuildServer by remember { mutableStateOf<ServerConfig?>(null) }
            if (rebuildDialogVisible) {
                lastRebuildServer = activeServer
            }
            val rebuildTarget = activeServer?.takeIf { it.isSubsonic } ?: lastRebuildServer
            if (rebuildTarget != null) {
                WeiloMochiDialog(
                    visible = rebuildDialogVisible,
                    onDismissRequest = { showRebuildIndexConfirm = false },
                    title = stringResource(R.string.settings_storage_rebuild_index_dialog_title),
                    message = stringResource(
                        R.string.settings_storage_rebuild_index_dialog_message,
                        rebuildTarget.name,
                    ),
                    icon = {
                        WeiloMochiIcon(
                            spec = WeiloMochiIcons.Refresh,
                            tint = colors.brandPrimary,
                            size = 28.dp,
                        )
                    },
                    actions = listOf(
                        weiloDialogAction(
                            label = stringResource(R.string.settings_cancel),
                            role = MochiDialogActionRole.Cancel,
                        ),
                        weiloDialogAction(
                            label = stringResource(R.string.settings_storage_rebuild_index_confirm),
                            role = MochiDialogActionRole.Destructive,
                            onClick = {
                                DebugEventRecorder.log("SETTINGS", "RebuildCatalogIndex -> ${rebuildTarget.id.value}")
                                onRebuildCatalogIndex()
                                toastController.showInfo(
                                    context.getString(R.string.settings_storage_rebuild_index_progress),
                                )
                            },
                        ),
                    ),
                )
            }
        }
        }
    }
}

@Composable
private fun SettingsMusicSources(
    activeServer: ServerConfig?,
    activeRouteRuntime: ServerRouteRuntimeState?,
    serverCount: Int,
    onOpenServerManager: () -> Unit,
    onSetBackgroundCatalogSyncEnabled: (ServerId, Boolean) -> Unit,
) {
    val colors = AmTheme.colors
    val countSuffix = if (serverCount > 1) {
        stringResource(R.string.settings_sources_count_suffix, serverCount)
    } else {
        ""
    }
    val sourceSummary = when {
        activeServer == null -> stringResource(R.string.settings_sources_none_selected)
        activeServer.isLocalFolder -> {
            val count = LocalFolderManifestCodec.decode(activeServer.primaryUrl).size
            stringResource(R.string.settings_sources_local_summary, activeServer.name, count)
        }
        activeServer.isPlugin -> {
            stringResource(R.string.settings_sources_plugin_summary, activeServer.name, countSuffix)
        }
        else -> {
            val activeEp = resolveActiveEndpoint(activeServer, activeRouteRuntime)
            val epLabel = activeEp?.effectiveLabel?.ifBlank { extractReadableHost(activeServer.primaryUrl) }
                ?: extractReadableHost(activeServer.primaryUrl)
            val latency = activeEp?.let { activeRouteRuntime?.endpointHealth?.get(it.id) }
                ?.takeIf { it.status == EndpointProbeStatus.REACHABLE }
                ?.latencyMs
            val routeSuffix = if (latency != null) "$epLabel (${latency}ms)" else epLabel
            stringResource(R.string.settings_sources_remote_summary, activeServer.name, routeSuffix, countSuffix)
        }
    }

    val leadingTileShape = remember { MochiRoundedRectangle(6.25.dp) }
    WeiloMochiListSection(header = stringResource(R.string.settings_section_sources)) {
        WeiloMochiListRow(
            title = stringResource(R.string.settings_sources_manage_title),
            subtitle = sourceSummary,
            chevron = true,
            leading = {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .background(colors.brandContainer, leadingTileShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.Library),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.brandPrimary),
                        modifier = Modifier.size(16.dp),
                    )
                }
            },
            onClick = onOpenServerManager,
            modifier = Modifier.testTag("settings_manage_servers"),
        )
        if (activeServer != null && activeServer.isSubsonic) {
            SettingsToggleRow(
                title = stringResource(R.string.settings_background_catalog_sync_title),
                subtitle = stringResource(R.string.settings_background_catalog_sync_subtitle),
                checked = activeServer.backgroundCatalogSyncEnabled,
                testTag = "settings_background_catalog_sync_switch",
                onCheckedChange = { enabled ->
                    DebugEventRecorder.log(
                        "SETTINGS",
                        "BackgroundCatalogSync(${activeServer.id.value}) -> $enabled",
                    )
                    onSetBackgroundCatalogSyncEnabled(activeServer.id, enabled)
                },
            )
        }
    }
}

@Composable
internal fun SettingsSectionHeader(title: String) {
    MochiListSectionHeader(
        text = title,
        color = AmTheme.colors.labelSecondary,
    )
}

@Composable
internal fun SettingsNavigationRow(
    title: String,
    titleColor: Color,
    testTag: String,
    enabled: Boolean = true,
    trailingText: String? = null,
    onClick: () -> Unit,
) {
    val baseColors = weiloMochiListColors()
    val resolvedColors = remember(baseColors, titleColor) {
        if (titleColor == baseColors.content) {
            baseColors
        } else {
            MochiListColors(
                container = baseColors.container,
                content = titleColor,
                secondary = baseColors.secondary,
                divider = baseColors.divider,
                highlight = baseColors.highlight,
                accent = baseColors.accent,
                destructive = baseColors.destructive,
                chevron = baseColors.chevron,
            )
        }
    }
    WeiloMochiListRow(
        title = title,
        value = trailingText?.takeIf { it.isNotBlank() },
        chevron = true,
        enabled = enabled,
        colors = resolvedColors,
        onClick = onClick,
        modifier = Modifier.testTag(testTag),
    )
}

@Composable
internal fun SettingsToggleRow(
    title: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    val rowInteractionSource = remember { MutableInteractionSource() }
    WeiloMochiListRow(
        title = title,
        subtitle = subtitle?.takeIf { it.isNotBlank() },
        enabled = enabled,
        trailing = {
            WeiloMochiSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
                modifier = Modifier.clearAndSetSemantics {},
            )
        },
        modifier = Modifier
            .testTag(testTag)
            .toggleable(
                value = checked,
                enabled = enabled,
                interactionSource = rowInteractionSource,
                indication = null,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
    )
}


@Composable
internal fun SettingsChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    WeiloMochiChip(
        label = label,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
    )
}

private class ThemeCardRevealAnchor {
    var coordinates: LayoutCoordinates? = null
    var lastPressLocal: Offset? = null

    fun resolveOriginInRoot(): Offset? {
        val coords = coordinates?.takeIf { it.isAttached } ?: return null
        val local = lastPressLocal
        lastPressLocal = null
        return if (local != null) coords.localToRoot(local) else coords.boundsInRoot().center
    }
}

private data class ThemeMiniatureCacheKey(
    val mode: AmThemeMode,
    val density: Float,
    val fontScale: Float,
    val screenWidthDp: Int,
    val customFontFamily: FontFamily?,
    val localeTag: String,
)

private val ThemeMiniatureBitmapCache: MutableMap<Any, ImageBitmap> =
    object : LinkedHashMap<Any, ImageBitmap>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, ImageBitmap>?): Boolean = size > 8
    }

@Composable
private fun ThemeModeMiniatureSelector(
    selectedMode: AmThemeMode,
    onSelectMode: (AmThemeMode, Offset?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val screenWidthDp = configuration.screenWidthDp
    val localeTag = configuration.locales.toLanguageTags()
    val customFontFamily = AmTheme.customFontFamily

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_theme_mode_title),
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
            color = colors.labelPrimary,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup()
                .testTag("theme_mode_segmented"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            AmThemeMode.entries.chunked(2).forEachIndexed { rowIdx, rowModes ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    rowModes.forEachIndexed { colIdx, option ->
                        val cardIndex = rowIdx * 2 + colIdx
                        val isSelected = option == selectedMode
                        val anchor = remember(option) { ThemeCardRevealAnchor() }
                        val previewKey = remember(
                            option,
                            density.density,
                            density.fontScale,
                            screenWidthDp,
                            customFontFamily,
                            localeTag,
                        ) {
                            ThemeMiniatureCacheKey(
                                mode = option,
                                density = density.density,
                                fontScale = density.fontScale,
                                screenWidthDp = screenWidthDp,
                                customFontFamily = customFontFamily,
                                localeTag = localeTag,
                            )
                        }
                        WeiloMochiSelectFrame(
                            selected = isSelected,
                            onClick = {
                                if (!isSelected) {
                                    onSelectMode(option, anchor.resolveOriginInRoot())
                                }
                            },
                            modifier = Modifier.weight(1f),
                            label = stringResource(themeModeLabelRes(option)),
                            showCheck = true,
                            cornerRadius = 18.dp,
                            frameModifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1.48f)
                                .onGloballyPositioned { anchor.coordinates = it }
                                .pointerInput(option) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            if (event.type == PointerEventType.Press) {
                                                anchor.lastPressLocal = event.changes.firstOrNull()?.position
                                            }
                                        }
                                    }
                                }
                                .testTag("settings_theme_mode_${option.name}"),
                        ) {
                            MochiPrerendered(
                                key = previewKey,
                                modifier = Modifier.fillMaxSize(),
                                // Stagger cold-open captures past the initial sheet spring and across separate frames.
                                settleMillis = 140L + cardIndex * 60L,
                                bitmapCache = ThemeMiniatureBitmapCache,
                            ) {
                                MochiMiniature(scale = 0.36f) {
                                    ThemeModeMiniaturePreview(mode = option)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeModeMiniaturePreview(mode: AmThemeMode) {
    when (mode) {
        AmThemeMode.SYSTEM -> {
            Box(modifier = Modifier.fillMaxSize()) {
                ThemeModeMiniatureCanvas(palette = AmLightColors)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithContent {
                            clipRect(left = size.width * 0.5f) {
                                this@drawWithContent.drawContent()
                            }
                        },
                ) {
                    ThemeModeMiniatureCanvas(palette = AmDarkColors)
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .width(1.5.dp)
                        .fillMaxHeight()
                        .background(Color.White.copy(alpha = 0.28f)),
                )
            }
        }
        AmThemeMode.LIGHT -> ThemeModeMiniatureCanvas(palette = AmLightColors)
        AmThemeMode.DARK -> ThemeModeMiniatureCanvas(palette = AmDarkColors)
        AmThemeMode.OLED_BLACK -> ThemeModeMiniatureCanvas(palette = AmOledBlackColors)
    }
}

@Composable
private fun ThemeModeMiniatureCanvas(palette: AmColors) {
    val cardShape = remember { MochiRoundedRectangle(18.dp) }
    val artworkShape = remember { MochiRoundedRectangle(12.dp) }
    val miniCoverShape = remember { MochiRoundedRectangle(8.dp) }
    val lineShape = remember { MochiCapsule }
    val cardBorderColor = if (palette.isOled) {
        Color.White.copy(alpha = 0.16f)
    } else {
        palette.separatorHairline.copy(alpha = 0.22f)
    }
    val heroBrush = remember(palette.brandPrimary) {
        Brush.linearGradient(
            colors = listOf(
                palette.brandPrimary,
                palette.brandPrimary.copy(alpha = 0.62f),
            ),
        )
    }
    val secondaryCoverBrush = remember(palette.surfaceElevated, palette.artworkPlaceholder) {
        Brush.linearGradient(
            colors = listOf(
                palette.artworkPlaceholder,
                palette.surfaceElevated,
            ),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bgGroupedPrimary)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                text = stringResource(R.string.settings_theme_preview_listen_now),
                style = AmTheme.typography.largeTitle.copy(
                    color = palette.labelPrimary,
                    fontSize = 26.sp,
                    lineHeight = 30.sp,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .background(palette.brandContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .background(palette.brandPrimary, CircleShape),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.surfaceCard, cardShape)
                .border(width = 1.dp, color = cardBorderColor, shape = cardShape)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .clip(artworkShape)
                            .background(heroBrush),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.76f)
                            .height(7.dp)
                            .background(palette.labelPrimary.copy(alpha = 0.82f), lineShape),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.48f)
                            .height(6.dp)
                            .background(palette.labelSecondary.copy(alpha = 0.50f), lineShape),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .clip(artworkShape)
                            .background(secondaryCoverBrush)
                            .border(width = 0.75.dp, color = palette.artworkBorder, shape = artworkShape),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.72f)
                            .height(7.dp)
                            .background(palette.labelPrimary.copy(alpha = 0.76f), lineShape),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.54f)
                            .height(6.dp)
                            .background(palette.labelSecondary.copy(alpha = 0.45f), lineShape),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .background(palette.surfaceElevated, MochiCapsule)
                .border(width = 1.dp, color = palette.glassBorderHighlight, shape = MochiCapsule)
                .padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(miniCoverShape)
                    .background(heroBrush),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.58f)
                        .height(7.dp)
                        .background(palette.labelPrimary.copy(alpha = 0.86f), lineShape),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.36f)
                        .height(5.dp)
                        .background(palette.labelSecondary.copy(alpha = 0.48f), lineShape),
                )
            }
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .background(palette.brandPrimary, CircleShape),
            )
        }
    }
}
