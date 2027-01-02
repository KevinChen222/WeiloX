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
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHost
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.data.AppLocaleController
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.navigation.IosParallaxSlideConfig
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.plugin.PluginDiagnosticLogExporter
import com.amplayer.navidrome.ui.settings.AdbMcpBridgeSubPage
import com.amplayer.navidrome.ui.settings.AdbPlaylistGrantsSubPage
import com.amplayer.navidrome.ui.settings.AdbPluginTestScopeSubPage
import com.amplayer.navidrome.ui.settings.AdbPreAuthPermissionsSubPage
import com.amplayer.navidrome.ui.settings.AdbTestSessionSettingsPage
import com.amplayer.navidrome.ui.settings.HifiDspSettingsPage
import com.amplayer.navidrome.ui.settings.LocalSettingsPopoverBackdropTracker
import com.amplayer.navidrome.ui.settings.LocalSettingsSheetController
import com.amplayer.navidrome.ui.settings.PersonalizationSettingsPage
import com.amplayer.navidrome.ui.settings.SettingsAboutUpdatesSubPage
import com.amplayer.navidrome.ui.settings.SettingsAppearanceActions
import com.amplayer.navidrome.ui.settings.SettingsAppearanceAssetsSubPage
import com.amplayer.navidrome.ui.settings.SettingsAppearanceState
import com.amplayer.navidrome.ui.settings.SettingsAppearanceSubPage
import com.amplayer.navidrome.ui.settings.SettingsAudioActions
import com.amplayer.navidrome.ui.settings.SettingsAudioOutputSubPage
import com.amplayer.navidrome.ui.settings.SettingsBackupSubPage
import com.amplayer.navidrome.ui.settings.SettingsConfirmationDialogState
import com.amplayer.navidrome.ui.settings.SettingsLocalScannerSubPage
import com.amplayer.navidrome.ui.settings.SettingsLyricsActions
import com.amplayer.navidrome.ui.settings.SettingsLyricsSubPage
import com.amplayer.navidrome.ui.settings.SettingsNavigationActions
import com.amplayer.navidrome.ui.settings.SettingsOfflineStorageSubPage
import com.amplayer.navidrome.ui.settings.SettingsPersonalizationActions
import com.amplayer.navidrome.ui.settings.SettingsPersonalizationState
import com.amplayer.navidrome.ui.settings.SettingsPlaybackAudioSubPage
import com.amplayer.navidrome.ui.settings.SettingsPluginDiagnosticsActions
import com.amplayer.navidrome.ui.settings.SettingsPopoverBackdropTracker
import com.amplayer.navidrome.ui.settings.SettingsSourceState
import com.amplayer.navidrome.ui.settings.SettingsStorageActions
import com.amplayer.navidrome.ui.settings.SettingsStorageRefreshEffect
import com.amplayer.navidrome.ui.settings.SettingsStorageState
import com.amplayer.navidrome.ui.settings.SettingsSubPage
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.SettingsSystemCompatSubPage
import com.amplayer.navidrome.ui.settings.rememberSettingsBackupSection
import com.amplayer.navidrome.ui.settings.rememberSettingsSheetController
import com.amplayer.navidrome.ui.settings.rememberSettingsStorageClearFeedbackState
import com.amplayer.navidrome.ui.settings.rememberSettingsStorageDisplayState
import com.amplayer.navidrome.ui.settings.resolveAppLanguageSelectionHandler
import com.amplayer.navidrome.ui.settings.settingsHomeItems
import com.amplayer.navidrome.update.UpdateCheckStatus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect

@Composable
fun SettingsCenterScreen(
    sourceState: SettingsSourceState = SettingsSourceState(),
    appearanceState: SettingsAppearanceState = SettingsAppearanceState(),
    appearanceActions: SettingsAppearanceActions = SettingsAppearanceActions(),
    playbackSettings: PlaybackSettings = PlaybackSettings(),
    audioActions: SettingsAudioActions = SettingsAudioActions(),
    lyricsPreferences: LyricsPreferences = LyricsPreferences(),
    lyricsActions: SettingsLyricsActions = SettingsLyricsActions(),
    storageState: SettingsStorageState = SettingsStorageState(),
    storageActions: SettingsStorageActions = SettingsStorageActions(),
    navigationActions: SettingsNavigationActions = SettingsNavigationActions(),
    personalizationState: SettingsPersonalizationState = SettingsPersonalizationState(),
    personalizationActions: SettingsPersonalizationActions = SettingsPersonalizationActions(),
    pluginDiagnostics: SettingsPluginDiagnosticsActions = SettingsPluginDiagnosticsActions(),
    updateCheckStatus: UpdateCheckStatus = UpdateCheckStatus.Idle,
    onCheckForUpdatesManually: () -> Unit = {},
    avatarSection: @Composable () -> Unit = {},
    fontSection: @Composable () -> Unit = {},
    backupSection: (@Composable () -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
    showBackdropScrim: Boolean = true,
    onDismissDragProgress: ((Float) -> Unit)? = null,
) {
    val activeServer = sourceState.activeServer
    val onBack = navigationActions.onBack
    val context = LocalContext.current
    val density = LocalDensity.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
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
    val rebuildIndexConfirmation = remember { SettingsConfirmationDialogState() }
    val resolvedStorageActions = remember(storageActions, rebuildIndexConfirmation) {
        storageActions.copy(requestRebuildIndex = rebuildIndexConfirmation::open)
    }
    val storageClearFeedbackState = rememberSettingsStorageClearFeedbackState(
        activeServerId = activeServer?.id,
        onSourceSwitched = resolvedStorageActions.clearScopedStorageFeedback,
    )
    val storageDisplayState = rememberSettingsStorageDisplayState(
        activeServer,
        sourceState.serverCount,
        playbackSettings,
        storageState.storageStats,
        storageState.perSourceStorageStats,
        storageClearFeedbackState,
        storageState.otherCacheLimitMb,
        storageState.cacheRefreshPreset,
        sourceState.activeServerSupportsFullCatalogSync,
    )
    val storageOwnerKey = resolvedStorageActions.refreshPerSourceStorageStats
        .takeIf { resolvedStorageActions.hasPerSourceStorageOwner }
    LaunchedEffect(storageOwnerKey, resolvedStorageActions.clearScopedStorageFeedback) {
        if (storageOwnerKey != null) resolvedStorageActions.clearScopedStorageFeedback()
    }
    SettingsStorageRefreshEffect(storageOwnerKey, storageState.storageStats.statsGeneration, activeServer?.id) {
        resolvedStorageActions.refreshPerSourceStorageStats()
    }
    val sheetController = LocalSettingsSheetController.current
        ?: rememberSettingsSheetController(rootListState = listState)
    remember(sheetController) { sheetController.consumePendingResetOnOpen() }
    val dismissSettings: () -> Unit = remember(sheetController, onBack) {
        { sheetController.markDismissed(); onBack() }
    }
    val rootListState = sheetController.rootListState
    val settingsContextMenuState = sheetController.settingsContextMenuState
    val settingsMenuBackdrop = rememberLiquidBackdrop()
    val rootTopBarBackdrop = rememberLiquidBackdrop()
    val settingsPopoverBackdropTracker = remember { SettingsPopoverBackdropTracker() }
    val settingsDialogTracker = rememberModalBackdropDemandTracker()
    val isOuterNavTransitioning = LocalIsNavTransitioning.current
    val sheetOverscroll = rememberMochiOverscrollEffect()
    val dragOffsetPx = remember { Animatable(0f) }
    val dragScope = rememberCoroutineScope()
    LaunchedEffect(sheetController.activeSubPage) {
        if (sheetController.activeSubPage != SettingsSubPage.ROOT && dragOffsetPx.value > 0f) {
            dragOffsetPx.snapTo(0f)
        }
    }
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
    val sheetPullToDismissConnection = remember(rootListState, dragOffsetPx, dismissThresholdPx, dragScope, dismissSettings) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val currentDrag = dragOffsetPx.value
                if (currentDrag > 0f && available.y < 0f) {
                    val next = (currentDrag + available.y).coerceAtLeast(0f)
                    dragScope.launch(start = CoroutineStart.UNDISPATCHED) { dragOffsetPx.snapTo(next) }
                    return Offset(0f, next - currentDrag)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val atTop = rootListState.firstVisibleItemIndex == 0 && rootListState.firstVisibleItemScrollOffset == 0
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
                        dismissSettings()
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
    val sheetRimColor = if (colors.isDark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.72f)
    DisposableEffect(settingsContextMenuState) {
        onDispose { settingsContextMenuState.dismissImmediately() }
    }
    BackHandler { sheetController.handleBack(dismissSettings) }

    val hasSettingsOverlay = settingsContextMenuState.isOverlayActive ||
        settingsPopoverBackdropTracker.isActive ||
        settingsDialogTracker.isActive
    val parentSubPage = sheetController.parentSubPage
    val allowSubPageBack = parentSubPage != null &&
        !hasSettingsOverlay &&
        !showPluginDiagnosticsDialog &&
        !rebuildIndexConfirmation.isVisible
    val navSlideConfig = remember(parentSubPage, allowSubPageBack, sheetController) {
        parentSubPage?.let { parent ->
            IosParallaxSlideConfig(
                retainKey = parent.name,
                retainState = parent,
                enableInteractiveSlideBack = allowSubPageBack,
                enablePredictiveBack = allowSubPageBack,
                onInteractiveSlideBackPop = { sheetController.popBack() },
            )
        }
    }
    val isRootTopBarScrolled by remember(rootListState) {
        derivedStateOf {
            rootListState.firstVisibleItemIndex > 0 || rootListState.firstVisibleItemScrollOffset > 0
        }
    }
    val topBlurFadeDistancePx = with(density) { 18.dp.toPx().coerceAtLeast(1f) }
    val rootTopBarBlurAlphaProvider: () -> Float = remember(rootListState, topBlurFadeDistancePx) {
        {
            when {
                rootListState.firstVisibleItemIndex > 0 -> 1f
                rootListState.firstVisibleItemScrollOffset <= 0 -> 0f
                else -> (rootListState.firstVisibleItemScrollOffset.toFloat() / topBlurFadeDistancePx).coerceIn(0f, 1f)
            }
        }
    }
    val openSubPage: (SettingsSubPage) -> Unit = { target ->
        dragScope.launch { dragOffsetPx.snapTo(0f) }
        sheetController.openSubPage(target)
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
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .height(16.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = dismissSettings,
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .padding(top = 12.dp)
                            .graphicsLayer { translationY = dragOffsetPx.value.coerceAtLeast(0f) }
                            .clip(sheetShape)
                            .background(colors.bgGroupedPrimary, sheetShape)
                            .border(width = 0.6.dp, color = sheetRimColor, shape = sheetShape)
                            .liquidGlassSource(backdrop = settingsMenuBackdrop, enabled = hasSettingsOverlay)
                            .testTag("settings_center_screen"),
                    ) {
                        IosParallaxNavHost(
                            targetState = sheetController.activeSubPage,
                            isRootSwitch = false,
                            isForward = sheetController.subPageNavForward,
                            contentKey = { it.name },
                            containerColor = colors.bgGroupedPrimary,
                            slideConfig = navSlideConfig,
                            modifier = Modifier.fillMaxSize(),
                        ) { page ->
                            val isInnerNavTransitioning = LocalIsNavTransitioning.current
                            val rootTopBarBackdropEnabled = isRootTopBarScrolled ||
                                isInnerNavTransitioning ||
                                hasSettingsOverlay
                            val freezeTopBlur = {
                                isOuterNavTransitioning || isInnerNavTransitioning || hasSettingsOverlay
                            }
                            val canSampleRootTopBar = {
                                !isOuterNavTransitioning && !isInnerNavTransitioning && rootTopBarBackdropEnabled
                            }
                            when (page) {
                                SettingsSubPage.ROOT -> {
                                    val rootTopBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
                                    RegisterAutomationScrollContainer(containerId = "settings", listState = rootListState)
                                    Box(modifier = Modifier.fillMaxSize().background(colors.bgGroupedPrimary)) {
                                        LazyColumn(
                                            state = rootListState,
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
                                                bottom = navBottomPadding + SettingsSubPageMetrics.SheetBottomClearanceExtra,
                                            ),
                                            verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
                                        ) {
                                            settingsHomeItems(
                                                sourceState = sourceState,
                                                appearanceState = appearanceState,
                                                playbackSettings = playbackSettings,
                                                lyricsPreferences = lyricsPreferences,
                                                storageDisplayState = storageDisplayState,
                                                pluginDiagnosticsAvailable = pluginDiagnostics.isAvailable,
                                                allPluginLogCount = allPluginLogCount,
                                                updateCheckStatus = updateCheckStatus,
                                                onOpenServerManager = navigationActions.onOpenServerManager,
                                                onOpenSubPage = openSubPage,
                                            )
                                        }
                                        Box(modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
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
                                                    .pointerInput(dismissThresholdPx, dismissSettings) {
                                                        detectVerticalDragGestures(
                                                            onDragEnd = {
                                                                if (dragOffsetPx.value >= dismissThresholdPx) {
                                                                    dismissSettings()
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
                                                                    dragScope.launch(start = CoroutineStart.UNDISPATCHED) {
                                                                        dragOffsetPx.snapTo(next)
                                                                    }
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
                                                        onClick = dismissSettings,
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
                                SettingsSubPage.BACKUP_RESTORE -> SettingsBackupSubPage(
                                    backup = backup,
                                    listState = sheetController.listStateFor(page),
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                                SettingsSubPage.LOCAL_SCANNER -> SettingsLocalScannerSubPage(
                                    sourceState = sourceState, onRescan = navigationActions.onRescanActiveLocalFolder,
                                    onFullRescan = navigationActions.onFullRescanActiveLocalFolder,
                                    listState = sheetController.listStateFor(page), onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                                SettingsSubPage.APPEARANCE -> SettingsAppearanceSubPage(
                                    appearanceState = appearanceState,
                                    appearanceActions = appearanceActions,
                                    resolvedAppLanguage = resolvedAppLanguage,
                                    onSelectAppLanguage = resolvedOnSelectAppLanguage,
                                    onOpenPersonalization = { openSubPage(SettingsSubPage.CUSTOMIZATION) },
                                    onOpenAppearanceAssets = { openSubPage(SettingsSubPage.APPEARANCE_ASSETS) },
                                    listState = sheetController.listStateFor(page),
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                                SettingsSubPage.CUSTOMIZATION -> PersonalizationSettingsPage(
                                    personalizationState = personalizationState,
                                    personalizationActions = personalizationActions,
                                    playbackSettings = playbackSettings, audioActions = audioActions,
                                    onBack = { sheetController.popBack() }, onCloseSettings = dismissSettings,
                                    listState = sheetController.listStateFor(page),
                                )
                                SettingsSubPage.APPEARANCE_ASSETS -> SettingsAppearanceAssetsSubPage(
                                    avatarSection = avatarSection,
                                    fontSection = fontSection,
                                    listState = sheetController.listStateFor(page),
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                                SettingsSubPage.PLAYBACK_AUDIO -> SettingsPlaybackAudioSubPage(
                                    playbackSettings = playbackSettings,
                                    audioActions = audioActions,
                                    personalizationState = personalizationState,
                                    personalizationActions = personalizationActions,
                                    onOpenHifiDsp = { openSubPage(SettingsSubPage.HIFI_DSP) },
                                    onOpenAudioOutput = { openSubPage(SettingsSubPage.AUDIO_OUTPUT) },
                                    listState = sheetController.listStateFor(page),
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                                SettingsSubPage.HIFI_DSP -> {
                                    val guardedDsp = com.amplayer.navidrome.ui.player.rememberDirectDsdConflictGuardedDspUpdater(
                                        currentDsp = playbackSettings.dspSettings, onUpdateDspSettings = audioActions.onUpdateDspSettings,
                                        onSwitchDsdToPcm = { audioActions.onUpdateDsdOutputMode(com.amplayer.navidrome.core.model.DsdOutputMode.ALWAYS_PCM) },
                                    )
                                    HifiDspSettingsPage(
                                        dspSettings = playbackSettings.dspSettings, directBypass = playbackSettings.directBypass,
                                        perDeviceProfilesEnabled = playbackSettings.perDeviceProfilesEnabled, perDeviceProfiles = playbackSettings.perDeviceProfiles,
                                        onDirectBypassChange = audioActions.onDirectBypass, onUpdateDspSettings = guardedDsp,
                                        onSetPerDeviceProfilesEnabled = audioActions.onSetPerDeviceProfilesEnabled, onUpdatePerDeviceProfile = audioActions.onUpdatePerDeviceProfile,
                                        onBack = { sheetController.popBack() }, onCloseSettings = dismissSettings, listState = sheetController.listStateFor(page),
                                    )
                                }
                                SettingsSubPage.AUDIO_OUTPUT -> SettingsAudioOutputSubPage(
                                    playbackSettings = playbackSettings,
                                    audioActions = audioActions,
                                    listState = sheetController.listStateFor(page),
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                                SettingsSubPage.LYRICS -> SettingsLyricsSubPage(
                                    lyricsPreferences = lyricsPreferences,
                                    statusBarLyricsEnabled = playbackSettings.statusBarLyricsEnabled,
                                    lockscreenLyricsEnabled = playbackSettings.lockscreenLyricsEnabled,
                                    lyricsActions = lyricsActions,
                                    listState = sheetController.listStateFor(page),
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                                SettingsSubPage.OFFLINE_STORAGE -> SettingsOfflineStorageSubPage(
                                    displayState = storageDisplayState,
                                    clearFeedbackState = storageClearFeedbackState,
                                    actions = resolvedStorageActions,
                                    listState = sheetController.listStateFor(page),
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                                SettingsSubPage.SYSTEM_COMPAT -> SettingsSystemCompatSubPage(
                                    pluginDiagnosticsAvailable = pluginDiagnostics.isAvailable,
                                    allPluginLogCount = allPluginLogCount,
                                    onOpenPluginDiagnostics = { showPluginDiagnosticsDialog = true },
                                    listState = sheetController.listStateFor(page),
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                                SettingsSubPage.ADB_TEST_SESSION -> AdbTestSessionSettingsPage(
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                    onOpenChildPage = openSubPage,
                                    listState = sheetController.listStateFor(page),
                                )
                                SettingsSubPage.ADB_PREAUTH_PERMISSIONS -> AdbPreAuthPermissionsSubPage(
                                    listState = sheetController.listStateFor(page),
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                                SettingsSubPage.ADB_PLUGIN_TEST_SCOPE -> AdbPluginTestScopeSubPage(
                                    listState = sheetController.listStateFor(page),
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                                SettingsSubPage.ADB_MCP_BRIDGE -> AdbMcpBridgeSubPage(
                                    listState = sheetController.listStateFor(page),
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                                SettingsSubPage.ADB_PLAYLIST_GRANTS -> AdbPlaylistGrantsSubPage(
                                    listState = sheetController.listStateFor(page),
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                                SettingsSubPage.ABOUT_UPDATES -> SettingsAboutUpdatesSubPage(
                                    updateCheckStatus = updateCheckStatus,
                                    onCheckForUpdatesManually = onCheckForUpdatesManually,
                                    includePrereleaseUpdates = personalizationState.includePrereleaseUpdates,
                                    onSetIncludePrereleaseUpdates = personalizationActions.onSetIncludePrereleaseUpdates,
                                    onOpenLicenses = navigationActions.onOpenLicenses,
                                    listState = sheetController.listStateFor(page),
                                    onBack = { sheetController.popBack() },
                                    onCloseSettings = dismissSettings,
                                )
                            }
                        }
                    }
                }
                SettingsRebuildCatalogIndexDialog(
                    showRebuildIndexConfirm = rebuildIndexConfirmation.isVisible,
                    activeServer = activeServer,
                    onDismiss = rebuildIndexConfirmation::dismiss,
                    onRebuildCatalogIndex = { rebuildIndexConfirmation.confirm(navigationActions.onRebuildCatalogIndex) },
                    canRebuildCatalogIndex = sourceState.activeServerSupportsFullCatalogSync,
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
