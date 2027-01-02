package com.amplayer.navidrome.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledMochiSpring
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.physics.rememberReducedMotion
import com.amplayer.navidrome.ui.downloads.DownloadsScreen
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.local.ConfirmedLocalFolderRemoval
import com.amplayer.navidrome.ui.lyrics.LyricsViewModel
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandCoordinateRoot
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.LocalSuppressDownloadsPlainBackHandler
import com.amplayer.navidrome.ui.navigation.MochiCardExpandClosingRecordState
import com.amplayer.navidrome.ui.navigation.MochiCardExpandCoordinateRootRef
import com.amplayer.navidrome.ui.navigation.MochiCardExpandDrawScratch
import com.amplayer.navidrome.ui.navigation.MochiCardExpandDriverState
import com.amplayer.navidrome.ui.navigation.MochiCardExpandFlightMemory
import com.amplayer.navidrome.ui.navigation.MochiCardExpandFrame
import com.amplayer.navidrome.ui.navigation.MochiCardExpandKey
import com.amplayer.navidrome.ui.navigation.MochiCardExpandMath
import com.amplayer.navidrome.ui.navigation.MochiCardExpandModalOverlays
import com.amplayer.navidrome.ui.navigation.MochiCardExpandOutlineShape
import com.amplayer.navidrome.ui.navigation.MochiCardExpandSourceHostGeometry
import com.amplayer.navidrome.ui.navigation.MochiCardPredictiveBackHandler
import com.amplayer.navidrome.ui.navigation.MochiCardPredictiveBackState
import com.amplayer.navidrome.ui.navigation.computeMochiPredictiveCardFrame
import com.amplayer.navidrome.ui.navigation.drawMochiCardExpandOver
import com.amplayer.navidrome.ui.navigation.mochiCardExpandCoordinateRoot
import com.amplayer.navidrome.ui.navigation.mochiCardExpandParkClosingContent
import com.amplayer.navidrome.ui.navigation.rememberMochiCardFramePeriodNanos
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.navigation.LocalMochiPredictiveBack
import ui.feice.mochi.navigation.MochiNavDefaults
import ui.feice.mochi.navigation.rememberMochiScreenCorners
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.settings.CustomAvatarSettingsSection
import com.amplayer.navidrome.ui.settings.CustomFontSettingsSection
import com.amplayer.navidrome.ui.settings.SettingsAppearanceState
import com.amplayer.navidrome.ui.settings.SettingsSourceState
import com.amplayer.navidrome.ui.settings.SettingsStorageState
import com.amplayer.navidrome.ui.settings.bindSettingsAppearanceActions
import com.amplayer.navidrome.ui.settings.LocalUsbAudioOutputUiState
import com.amplayer.navidrome.ui.settings.bindSettingsAudioActions
import com.amplayer.navidrome.ui.settings.bindSettingsLyricsActions
import com.amplayer.navidrome.ui.settings.bindSettingsNavigationActions
import com.amplayer.navidrome.ui.settings.bindSettingsPersonalizationActions
import com.amplayer.navidrome.ui.settings.bindSettingsPersonalizationState
import com.amplayer.navidrome.ui.settings.bindSettingsPluginDiagnosticsActions
import com.amplayer.navidrome.ui.settings.bindSettingsStorageActions
import com.amplayer.navidrome.ui.settings.rememberBackupImportTrigger
import com.amplayer.navidrome.update.AppUpdateViewModel
import kotlinx.collections.immutable.persistentListOf

internal fun shouldResetDownloadsScrollOnModalOpen(
    wasClosed: Boolean,
    targetModal: AppShellModalOverlay,
    downloadsReturnTarget: AppShellModalOverlay,
): Boolean = wasClosed &&
    targetModal == AppShellModalOverlay.DOWNLOADS &&
    downloadsReturnTarget == AppShellModalOverlay.NONE

/**
 * Layer 1.5 GPU-cheap modal overlay host (Settings / Downloads / Servers / Licenses).
 *
 * Stays mounted so Settings/Servers/Licenses scroll states survive modal dismissal/re-entry
 * pixel-for-pixel, while fresh Library -> Downloads entries reset to top on Frame 0 (matching all
 * other Library sub-lists) and keeping all ViewModel subscriptions strictly inside their child hosts.
 */
@Composable
internal fun AppShellModalOverlayHost(
    isSignedIn: Boolean,
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    lyricsViewModel: LyricsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    onSettledModalOcclusionChanged: (Boolean) -> Unit = {},
) {
    val settingsListState = rememberLazyListState()
    val serverListState = rememberLazyListState()
    var downloadsEntryId by remember { mutableLongStateOf(0L) }
    val licensesListState = rememberLazyListState()
    val modalProgress = remember { Animatable(0f) }
    val modalPresentSpring = rememberScaledMochiSpring(AmMotion.Present)
    val modalDismissSpring = rememberScaledMochiSpring(AmMotion.Settle)
    var settingsDragProgress by remember { mutableFloatStateOf(0f) }
    val amColors = AmTheme.colors
    val density = LocalDensity.current
    val statusBarTopPx = WindowInsets.statusBars.getTop(density).toFloat()
    val slowMotionFactor = LocalAmMotionConfig.current.slowMotionFactor
    val reduceMotion = mochiReduceMotion() || rememberReducedMotion()
    val mochiCardRegistry = LocalMochiCardExpandRegistry.current
    val mochiScreenCorners = rememberMochiScreenCorners()
    val framePeriodNanos = rememberMochiCardFramePeriodNanos()
    val mochiNavSpec = MochiNavDefaults.spec(
        sourceScrim = Color.Black.copy(alpha = MochiCardExpandMath.sourceScrimMaxAlpha(amColors.isDark)),
    )
    val predictiveFallbackCornerPx = with(density) { MochiCardExpandMath.PREDICTIVE_FALLBACK_CORNER_DP.dp.toPx() }
    val predictiveBackEnabled = LocalMochiPredictiveBack.current
    val predictiveScope = rememberCoroutineScope()
    val downloadsFlightMemory = remember { MochiCardExpandFlightMemory() }
    val downloadsDriver = remember(downloadsFlightMemory) { MochiCardExpandDriverState(downloadsFlightMemory) }
    val downloadsPredictiveBack = remember { MochiCardPredictiveBackState<Unit>() }
    val downloadsDrawScratch = remember { MochiCardExpandDrawScratch() }
    val downloadsClosingLayer = rememberGraphicsLayer()
    val downloadsClosingRecordState = remember { MochiCardExpandClosingRecordState() }
    var downloadsFlightVersion by remember { mutableIntStateOf(0) }
    var downloadsRegistryFlightVersion by remember { mutableIntStateOf(0) }
    var modalHostOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var modalHostSizePx by remember { mutableStateOf(Size.Zero) }
    var downloadsMochiSource by remember { mutableStateOf<MochiCardExpandSourceHostGeometry?>(null) }
    var isDownloadsMochiClosing by remember { mutableStateOf(false) }
    var wasDownloadsOpenedWithMochi by remember { mutableStateOf(false) }
    val readDownloadsExpandFraction = remember(downloadsDriver) {
        { downloadsDriver.readProgress(downloadsFlightVersion).coerceIn(0f, 1f) }
    }
    DisposableEffect(downloadsPredictiveBack) { onDispose { downloadsPredictiveBack.clearImmediately() } }

    LaunchedEffect(navState.modalOverlay) {
        settingsDragProgress = 0f
        val effectiveOrigin = if (modalHostSizePx.width > 1f) modalHostOriginInRoot else mochiCardRegistry?.hostOriginInRoot ?: Offset.Zero
        val effectiveSize = if (modalHostSizePx.width > 1f && modalHostSizePx.height > 1f) modalHostSizePx else mochiCardRegistry?.hostViewportSize ?: Size.Zero
        val prevMochiSource = downloadsMochiSource
        val prevVersion = downloadsFlightVersion
        val curP = Snapshot.withoutReadObservation { downloadsDriver.readProgress(prevVersion) }
        val curM = Snapshot.withoutReadObservation { downloadsDriver.readMove(prevVersion) }
        val curF = Snapshot.withoutReadObservation { downloadsDriver.readFade(prevVersion) }
        val curB = Snapshot.withoutReadObservation { downloadsDriver.readBack(prevVersion) }
        fun sampleReversalFrame(src: MochiCardExpandSourceHostGeometry): MochiCardExpandFrame {
            val live = mochiCardRegistry?.resolveLiveSourceGeometry(src) ?: src
            val sampleSize = effectiveSize.takeIf { it.width > 1f && it.height > 1f }
                ?: Size(with(density) { 412.dp.toPx() }, with(density) { 900.dp.toPx() })
            return downloadsDriver.computeFrame(
                prevVersion, sampleSize, live, with(density) { live.cornerRadiusDp.dp.toPx() },
                live.containerColor, amColors.bgGroupedPrimary, mochiScreenCorners,
                predictiveFallbackCornerPx, amColors.isDark, mochiNavSpec,
                hasActiveSharedFlight = mochiCardRegistry?.hasActiveSharedFlightFor(live.key, live.sourceId) == true,
            )
        }
        if (navState.modalOverlay != AppShellModalOverlay.NONE) {
            val wasClosed = navState.renderedModalOverlay == AppShellModalOverlay.NONE
            if (shouldResetDownloadsScrollOnModalOpen(wasClosed, navState.modalOverlay, navState.downloadsReturnTarget)) downloadsEntryId += 1L
            val downloadsSource = if (
                (wasClosed || wasDownloadsOpenedWithMochi) && navState.modalOverlay == AppShellModalOverlay.DOWNLOADS &&
                navState.downloadsReturnTarget == AppShellModalOverlay.NONE && !reduceMotion && mochiCardRegistry != null &&
                effectiveSize.width > 1f && effectiveSize.height > 1f
            ) {
                mochiCardRegistry.resolveSourceInHost(
                    MochiCardExpandKey.Downloads, BrowseRoute.TabRoot, effectiveOrigin, effectiveSize.width, effectiveSize.height, requirePendingTap = wasClosed,
                ) ?: prevMochiSource?.takeIf { !wasClosed }
            } else null
            if (downloadsSource != null && mochiCardRegistry != null) {
                val isReversal = prevMochiSource != null && curP > 0.001f
                val version = downloadsFlightVersion + 1
                downloadsFlightVersion = version
                isDownloadsMochiClosing = false; downloadsClosingRecordState.reset()
                downloadsMochiSource = downloadsSource
                wasDownloadsOpenedWithMochi = true
                downloadsDriver.prepareStart(
                    isClosing = false, isReversal = isReversal, curP = curP, curM = curM, curF = curF, curB = curB,
                    reversalSampleFrame = if (isReversal) sampleReversalFrame(prevMochiSource) else null,
                    sourceKey = MochiCardExpandKey.Downloads,
                )
                mochiCardRegistry.beginFlight(downloadsSource, isClosing = false, readDownloadsExpandFraction, statusBarTopPx)
                val flightVer = mochiCardRegistry.activeFlightVersion
                downloadsRegistryFlightVersion = flightVer
                navState.renderedModalOverlay = navState.modalOverlay
                if (!isReversal) modalProgress.snapTo(0f)
                downloadsDriver.runFlight(version, isClosing = false, wasExactReversal = isReversal, slowMotionFactor, framePeriodNanos)
                modalProgress.snapTo(1f)
                downloadsMochiSource = null
                mochiCardRegistry.clearFlight(expectedFlightVersion = flightVer)
            } else {
                if (navState.modalOverlay != AppShellModalOverlay.DOWNLOADS) wasDownloadsOpenedWithMochi = false
                isDownloadsMochiClosing = false; downloadsClosingRecordState.reset()
                downloadsMochiSource = null
                mochiCardRegistry?.clearFlight(expectedFlightVersion = downloadsRegistryFlightVersion)
                navState.renderedModalOverlay = navState.modalOverlay
                if (wasClosed) withFrameNanos { }
                modalProgress.animateTo(targetValue = 1f, animationSpec = modalPresentSpring)
            }
        } else if (navState.renderedModalOverlay != AppShellModalOverlay.NONE) {
            val closingDownloadsSource = if (
                navState.renderedModalOverlay == AppShellModalOverlay.DOWNLOADS && wasDownloadsOpenedWithMochi &&
                navState.downloadsReturnTarget == AppShellModalOverlay.NONE && !reduceMotion && mochiCardRegistry != null &&
                effectiveSize.width > 1f && effectiveSize.height > 1f
            ) {
                mochiCardRegistry.resolveSourceInHost(
                    MochiCardExpandKey.Downloads, BrowseRoute.TabRoot, effectiveOrigin, effectiveSize.width, effectiveSize.height, requirePendingTap = false,
                ) ?: prevMochiSource
            } else null
            if (closingDownloadsSource != null && mochiCardRegistry != null) {
                val isReversal = prevMochiSource != null && curP < 0.999f
                val version = downloadsFlightVersion + 1
                downloadsFlightVersion = version
                downloadsClosingRecordState.reset(); isDownloadsMochiClosing = true
                downloadsMochiSource = closingDownloadsSource
                downloadsDriver.prepareStart(
                    isClosing = true, isReversal = isReversal, curP = curP, curM = curM, curF = curF, curB = curB,
                    reversalSampleFrame = if (isReversal) sampleReversalFrame(prevMochiSource) else null,
                    sourceKey = MochiCardExpandKey.Downloads,
                )
                mochiCardRegistry.beginFlight(closingDownloadsSource, isClosing = true, readDownloadsExpandFraction, statusBarTopPx)
                val flightVer = mochiCardRegistry.activeFlightVersion
                downloadsRegistryFlightVersion = flightVer
                downloadsDriver.runFlight(version, isClosing = true, wasExactReversal = isReversal, slowMotionFactor, framePeriodNanos)
                modalProgress.snapTo(0f)
                mochiCardRegistry.clearFlight(expectedFlightVersion = flightVer)
            } else {
                isDownloadsMochiClosing = false; downloadsClosingRecordState.reset()
                downloadsMochiSource = null
                mochiCardRegistry?.clearFlight(expectedFlightVersion = downloadsRegistryFlightVersion)
                if (prevMochiSource != null && modalProgress.value <= 0.001f) modalProgress.snapTo(curP.coerceIn(0f, 1f))
                modalProgress.animateTo(targetValue = 0f, animationSpec = modalDismissSpring)
            }
            navState.renderedModalOverlay = AppShellModalOverlay.NONE
            downloadsMochiSource = null; isDownloadsMochiClosing = false; downloadsClosingRecordState.reset()
            wasDownloadsOpenedWithMochi = false
        }
    }

    DisposableEffect(mochiCardRegistry) {
        onDispose { mochiCardRegistry?.clearFlight(expectedFlightVersion = downloadsRegistryFlightVersion) }
    }

    var lastConfirmedFolderRemoval by remember { mutableStateOf<ConfirmedLocalFolderRemoval?>(null) }
    var nextFolderRemovalId by remember { mutableLongStateOf(0L) }
    val modalBackdrop = rememberLiquidBackdrop()
    val modalBackdropTracker = rememberModalBackdropDemandTracker()
    val hasRenderedModal = navState.renderedModalOverlay != AppShellModalOverlay.NONE
    val canPredictiveDownloadsBack = predictiveBackEnabled && !reduceMotion &&
        navState.modalOverlay == AppShellModalOverlay.DOWNLOADS &&
        navState.renderedModalOverlay == AppShellModalOverlay.DOWNLOADS &&
        navState.downloadsReturnTarget == AppShellModalOverlay.NONE &&
        wasDownloadsOpenedWithMochi && downloadsMochiSource == null
    val isDownloadsPredictivePreview = !reduceMotion && downloadsMochiSource == null &&
        downloadsPredictiveBack.isActive && navState.renderedModalOverlay == AppShellModalOverlay.DOWNLOADS
    DisposableEffect(mochiCardRegistry, isDownloadsPredictivePreview) {
        if (isDownloadsPredictivePreview) mochiCardRegistry?.setPredictiveBackActive(true)
        onDispose { if (isDownloadsPredictivePreview) mochiCardRegistry?.setPredictiveBackActive(false) }
    }
    LaunchedEffect(canPredictiveDownloadsBack) {
        if (!canPredictiveDownloadsBack && downloadsPredictiveBack.isActive) downloadsPredictiveBack.clearImmediately()
    }
    MochiCardPredictiveBackHandler(
        enabled = canPredictiveDownloadsBack,
        predictiveBackState = downloadsPredictiveBack,
        flightMemory = downloadsFlightMemory,
        scope = predictiveScope,
        slowMotionFactor = slowMotionFactor,
        resolveGestureTarget = { Unit to MochiCardExpandKey.Downloads },
        isCurrentKeyMatching = {
            navState.modalOverlay == AppShellModalOverlay.DOWNLOADS &&
                navState.downloadsReturnTarget == AppShellModalOverlay.NONE
        },
        onCommitPop = {
            navState.openModal(AppShellModalOverlay.NONE, forward = false, onRefreshStorageStats = downloadsViewModel::refreshStorageStats)
        },
    )
    val isSettledModalOccluding by remember(navState, modalProgress, downloadsPredictiveBack) {
        derivedStateOf {
            navState.modalOverlay != AppShellModalOverlay.NONE &&
                navState.renderedModalOverlay != AppShellModalOverlay.NONE &&
                downloadsMochiSource == null &&
                !downloadsPredictiveBack.isActive &&
                !modalProgress.isRunning &&
                modalProgress.value >= 0.999f &&
                settingsDragProgress <= 0.001f
        }
    }
    LaunchedEffect(isSettledModalOccluding) {
        onSettledModalOcclusionChanged(isSettledModalOccluding)
    }
    DisposableEffect(Unit) {
        onDispose { onSettledModalOcclusionChanged(false) }
    }

    CompositionLocalProvider(LocalModalBackdropDemandTracker provides modalBackdropTracker) {
        ServerRemovalOverlayHost(
            serverSessionViewModel = serverSessionViewModel,
            navState = navState,
            backdrop = if (hasRenderedModal) modalBackdrop else LocalLiquidBackdrop.current,
            onFolderRemovalConfirmed = { folderUri ->
                nextFolderRemovalId += 1L
                lastConfirmedFolderRemoval = ConfirmedLocalFolderRemoval(
                    uri = folderUri,
                    requestId = nextFolderRemovalId,
                )
            },
        ) { confirmationVisible ->
            if (!hasRenderedModal) return@ServerRemovalOverlayHost

            val activeModalToRender = if (navState.modalOverlay != AppShellModalOverlay.NONE) {
                navState.modalOverlay
            } else {
                navState.renderedModalOverlay
            }
            val modalDismissPointerGuard = if (navState.modalOverlay == AppShellModalOverlay.NONE) {
                Modifier.pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            } else {
                Modifier
            }

            val activeDownloadsMochi = downloadsMochiSource
            val modalCoordRootRef = remember { MochiCardExpandCoordinateRootRef() }
            fun computeDownloadsFrame(size: Size, src: MochiCardExpandSourceHostGeometry): MochiCardExpandFrame {
                val currentSource = mochiCardRegistry?.resolveLiveSourceGeometry(src) ?: src
                return downloadsDriver.computeFrame(
                    downloadsFlightVersion, size, currentSource, with(density) { currentSource.cornerRadiusDp.dp.toPx() },
                    currentSource.containerColor, amColors.bgGroupedPrimary, mochiScreenCorners,
                    predictiveFallbackCornerPx, amColors.isDark, mochiNavSpec,
                    hasActiveSharedFlight = mochiCardRegistry?.hasActiveSharedFlightFor(currentSource.key, currentSource.sourceId) == true,
                )
            }

            fun computeDownloadsPredictiveFrame(size: Size): MochiCardExpandFrame = computeMochiPredictiveCardFrame(
                downloadsPredictiveBack.currentBackProgress, downloadsPredictiveBack.swipeEdge,
                downloadsPredictiveBack.dragOffsetYPx, size, mochiScreenCorners,
                predictiveFallbackCornerPx, amColors.isDark, mochiNavSpec,
            )
            val isMochiModalMorphActive = activeDownloadsMochi != null || isDownloadsPredictivePreview
            fun computeActiveDownloadsModalFrame(size: Size): MochiCardExpandFrame =
                if (activeDownloadsMochi != null) computeDownloadsFrame(size, activeDownloadsMochi) else computeDownloadsPredictiveFrame(size)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { coords ->
                        if (coords.isAttached) {
                            val pos = coords.positionInRoot()
                            val w = coords.size.width.toFloat()
                            val h = coords.size.height.toFloat()
                            if (pos.x.isFinite() && pos.y.isFinite() && w > 1f && h > 1f) {
                                modalHostOriginInRoot = pos
                                modalHostSizePx = Size(w, h)
                            }
                        }
                    }
                    .liquidGlassSource(
                        backdrop = modalBackdrop,
                        enabled = confirmationVisible || modalBackdropTracker.isActive,
                    ),
            ) {
                if (isMochiModalMorphActive) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawBehind {
                                val frame = computeActiveDownloadsModalFrame(size)
                                if (frame.underScrimAlpha > 0.001f) drawRect(Color.Black.copy(alpha = frame.underScrimAlpha))
                            },
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val baseScrim = if (amColors.isDark) 0.52f else 0.34f
                                val dragFade = 1f - settingsDragProgress.coerceIn(0f, 1f) * 0.75f
                                alpha = (modalProgress.value.coerceIn(0f, 1f) * baseScrim * dragFade).coerceIn(0f, 1f)
                            }
                            .background(Color.Black),
                    )
                }

                val isParkedDownloadsClose = isDownloadsMochiClosing && activeDownloadsMochi != null
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (isParkedDownloadsClose) {
                                Modifier.mochiCardExpandParkClosingContent(downloadsClosingLayer, downloadsClosingRecordState)
                            } else {
                                Modifier.graphicsLayer {
                                    if (isMochiModalMorphActive) {
                                        val frame = computeActiveDownloadsModalFrame(size)
                                        shape = MochiCardExpandOutlineShape(frame.outline); clip = true; alpha = frame.containerAlpha
                                    } else {
                                        val p = modalProgress.value.coerceIn(0f, 1f)
                                        transformOrigin = TransformOrigin.Center; translationY = lerp(size.height * 0.065f, 0f, p)
                                        scaleX = 1f; scaleY = 1f; alpha = (p * 1.6f).coerceIn(0f, 1f); clip = false
                                    }
                                }
                            },
                        )
                        .then(modalDismissPointerGuard),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                if (isMochiModalMorphActive && !isParkedDownloadsClose) {
                                    val frame = computeActiveDownloadsModalFrame(size)
                                    transformOrigin = TransformOrigin(0f, 0f)
                                    translationX = frame.rect.left; translationY = frame.rect.top
                                    scaleX = frame.pageScale; scaleY = frame.pageScale; alpha = 1f
                                } else {
                                    transformOrigin = TransformOrigin.Center
                                    translationX = 0f; translationY = 0f; scaleX = 1f; scaleY = 1f; alpha = 1f
                                }
                            }
                            .mochiCardExpandCoordinateRoot(modalCoordRootRef)
                            .then(
                                if (activeDownloadsMochi != null && !isParkedDownloadsClose) {
                                    Modifier.drawWithContent {
                                        val frame = computeDownloadsFrame(size, activeDownloadsMochi)
                                        drawContent()
                                        drawMochiCardExpandOver(
                                            frame = frame,
                                            source = mochiCardRegistry?.resolveLiveSourceGeometry(activeDownloadsMochi) ?: activeDownloadsMochi,
                                            registry = mochiCardRegistry,
                                            scratch = downloadsDrawScratch,
                                        )
                                    }
                                } else Modifier,
                            ),
                    ) {
                        CompositionLocalProvider(
                            LocalLiquidBackdrop provides modalBackdrop,
                            LocalMochiCardExpandCoordinateRoot provides modalCoordRootRef,
                            LocalSuppressDownloadsPlainBackHandler provides canPredictiveDownloadsBack,
                            LocalIsNavTransitioning provides (LocalIsNavTransitioning.current || isMochiModalMorphActive),
                        ) {
                            ProvideWeiloMochiBackdrop(modalBackdrop) {
                                IosParallaxNavHost(
                                    targetState = activeModalToRender,
                                    isRootSwitch = false,
                                    isForward = navState.modalNavForward,
                                    contentKey = { it.name },
                                    containerColor = Color.Transparent,
                                ) { modalScreen ->
                                    when (modalScreen) {
                                        AppShellModalOverlay.SETTINGS -> {
                                            SettingsModalHost(
                                                serverSessionViewModel = serverSessionViewModel,
                                                libraryBrowseViewModel = libraryBrowseViewModel,
                                                uiSettingsViewModel = uiSettingsViewModel,
                                                lyricsViewModel = lyricsViewModel,
                                                downloadsViewModel = downloadsViewModel,
                                                navState = navState,
                                                listState = settingsListState,
                                                onDismissDragProgress = { settingsDragProgress = it },
                                            )
                                        }

                                        AppShellModalOverlay.DOWNLOADS -> {
                                            key(downloadsEntryId) {
                                                val freshDownloadsListState = rememberLazyListState()
                                                DownloadsModalHost(
                                                    serverSessionViewModel = serverSessionViewModel,
                                                    uiSettingsViewModel = uiSettingsViewModel,
                                                    downloadsViewModel = downloadsViewModel,
                                                    navState = navState,
                                                    listState = freshDownloadsListState,
                                                )
                                            }
                                        }

                                        AppShellModalOverlay.SERVERS -> {
                                            ServersModalHost(
                                                serverSessionViewModel = serverSessionViewModel,
                                                libraryBrowseViewModel = libraryBrowseViewModel,
                                                navState = navState,
                                                listState = serverListState,
                                                confirmedLocalFolderRemoval = lastConfirmedFolderRemoval,
                                            )
                                        }

                                        AppShellModalOverlay.LICENSES -> {
                                            OpenSourceLicensesScreen(
                                                onBack = {
                                                    val backTarget = if (isSignedIn) {
                                                        AppShellModalOverlay.SETTINGS
                                                    } else {
                                                        AppShellModalOverlay.NONE
                                                    }
                                                    navState.openModal(backTarget, forward = false)
                                                },
                                                listState = licensesListState,
                                            )
                                        }

                                        AppShellModalOverlay.NONE -> Unit
                                    }
                                }
                            }
                        }
                    }
                }
                if (activeDownloadsMochi != null) {
                    MochiCardExpandModalOverlays(
                        mochiCardRegistry, activeDownloadsMochi, isParkedDownloadsClose,
                        downloadsClosingLayer, downloadsClosingRecordState, statusBarTopPx,
                    ) { size -> computeDownloadsFrame(size, activeDownloadsMochi) }
                }
            }
        }
    }
}

@Composable
private fun ServerRemovalOverlayHost(
    serverSessionViewModel: ServerSessionViewModel,
    navState: AppShellNavigationState,
    backdrop: LiquidBackdrop?,
    onFolderRemovalConfirmed: (String) -> Unit,
    content: @Composable (confirmationVisible: Boolean) -> Unit,
) {
    val pending by serverSessionViewModel.pendingRemoval.collectAsStateWithLifecycle()
    val formState by serverSessionViewModel.formState.collectAsStateWithLifecycle()
    val confirmation = pending?.let { request ->
        if (request.folderUri == null) {
            ServerConfirmation.deleteLibraryWithImpact(request.name, request.impact)
        } else {
            ServerConfirmation(
                R.string.server_settings_delete_folder_title,
                R.string.server_settings_delete_folder_body,
                request.name,
            )
        }
    }
    ServerConfirmationHost(
        confirmation = confirmation,
        onDismiss = serverSessionViewModel::dismissPendingRemoval,
        onConfirm = {
            pending?.let { request ->
                val confirmedFolderUri = request.folderUri
                serverSessionViewModel.confirmPendingRemoval(request)
                if (confirmedFolderUri != null) {
                    onFolderRemovalConfirmed(confirmedFolderUri)
                } else if (navState.modalOverlay == AppShellModalOverlay.SETTINGS) {
                    navState.closeModal()
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
        backdrop = backdrop,
        isSubmitting = formState.isSubmitting,
        content = content,
    )
}

@Composable
private fun SettingsModalHost(
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    lyricsViewModel: LyricsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    listState: LazyListState,
    onDismissDragProgress: (Float) -> Unit = {},
) {
    val activeServer by serverSessionViewModel.activeServer.collectAsStateWithLifecycle()
    val servers by serverSessionViewModel.servers.collectAsStateWithLifecycle()
    val routeRuntimeStates by serverSessionViewModel.routeRuntimeStates.collectAsStateWithLifecycle()
    val isRefreshing by libraryBrowseViewModel.isRefreshing.collectAsStateWithLifecycle()
    val uiPrefs by uiSettingsViewModel.uiPrefs.collectAsStateWithLifecycle()
    val themeMode by uiSettingsViewModel.themeMode.collectAsStateWithLifecycle()
    val glassTier by uiSettingsViewModel.glassTier.collectAsStateWithLifecycle()
    val glassBlurStrength by uiSettingsViewModel.glassBlurStrength.collectAsStateWithLifecycle()
    val playbackSettings by uiSettingsViewModel.playbackSettings.collectAsStateWithLifecycle()
    val usbOutputUiState by uiSettingsViewModel.usbOutputUiState.collectAsStateWithLifecycle()
    val lyricsPreferences by lyricsViewModel.preferences.collectAsStateWithLifecycle()
    val storageStats by downloadsViewModel.storageStats.collectAsStateWithLifecycle()
    val perSourceStorageStats by uiSettingsViewModel.perSourceStorageStats.collectAsStateWithLifecycle()
    val pluginSourceViewModel: PluginSourceViewModel = viewModel()
    val appUpdateViewModel: AppUpdateViewModel = viewModel()
    val updateUiState by appUpdateViewModel.uiState.collectAsStateWithLifecycle()
    val appearanceActions = remember(uiSettingsViewModel) { bindSettingsAppearanceActions(uiSettingsViewModel) }
    val audioActions = remember(uiSettingsViewModel) { bindSettingsAudioActions(uiSettingsViewModel) }
    val lyricsActions = remember(lyricsViewModel, downloadsViewModel) {
        bindSettingsLyricsActions(lyricsViewModel, downloadsViewModel)
    }
    val storageActions = remember(uiSettingsViewModel, downloadsViewModel, navState) {
        bindSettingsStorageActions(
            uiSettingsViewModel = uiSettingsViewModel,
            downloadsViewModel = downloadsViewModel,
            onOpenDownloads = {
                navState.openDownloadsFrom(
                    returnTarget = AppShellModalOverlay.SETTINGS,
                    onRefreshStorageStats = downloadsViewModel::refreshStorageStats,
                )
            },
        )
    }
    val navigationActions = remember(serverSessionViewModel, libraryBrowseViewModel, navState) {
        bindSettingsNavigationActions(
            serverSessionViewModel = serverSessionViewModel,
            libraryBrowseViewModel = libraryBrowseViewModel,
            onBack = {
                navState.closeModal()
                libraryBrowseViewModel.ensureListenNowLoaded()
            },
            onOpenServerManager = { navState.openServersFrom(AppShellModalOverlay.SETTINGS) },
            onOpenLicenses = { navState.openModal(AppShellModalOverlay.LICENSES, forward = true) },
        )
    }
    val personalizationState = remember(uiPrefs) { bindSettingsPersonalizationState(uiPrefs) }
    val personalizationActions = remember(uiSettingsViewModel) { bindSettingsPersonalizationActions(uiSettingsViewModel) }
    val pluginDiagnostics = remember(pluginSourceViewModel) { bindSettingsPluginDiagnosticsActions(pluginSourceViewModel) }

    LaunchedEffect(downloadsViewModel) {
        downloadsViewModel.clearStorageFeedback()
        downloadsViewModel.refreshStorageStats()
    }
    val activeSupportsFullSync by libraryBrowseViewModel.activeSupportsFullCatalogSync.collectAsStateWithLifecycle()
    androidx.compose.runtime.CompositionLocalProvider(LocalUsbAudioOutputUiState provides usbOutputUiState) {
        SettingsCenterScreen(
            sourceState = SettingsSourceState(
                activeServer = activeServer, serverCount = servers.size,
                activeRouteRuntime = activeServer?.let { routeRuntimeStates[it.id] }, isLocalScanning = isRefreshing,
                activeServerSupportsFullCatalogSync = activeServer?.let { !it.isLocalFolder } == true && activeSupportsFullSync,
            ),
            appearanceState = SettingsAppearanceState(themeMode = themeMode, glassTier = glassTier, glassBlurStrength = glassBlurStrength),
            appearanceActions = appearanceActions,
            playbackSettings = playbackSettings,
            audioActions = audioActions,
            lyricsPreferences = lyricsPreferences,
            lyricsActions = lyricsActions,
            storageState = SettingsStorageState(
                storageStats = storageStats,
                perSourceStorageStats = perSourceStorageStats,
                otherCacheLimitMb = uiPrefs.otherCacheLimitMb,
                cacheRefreshPreset = uiPrefs.cacheRefreshPreset,
            ),
            storageActions = storageActions,
            navigationActions = navigationActions,
            personalizationState = personalizationState,
            personalizationActions = personalizationActions,
            pluginDiagnostics = pluginDiagnostics,
            updateCheckStatus = updateUiState.checkStatus,
            onCheckForUpdatesManually = appUpdateViewModel::checkForUpdatesManually,
            avatarSection = { CustomAvatarSettingsSection(viewModel = uiSettingsViewModel) },
            fontSection = { CustomFontSettingsSection(viewModel = uiSettingsViewModel) },
            listState = listState,
            showBackdropScrim = false,
            onDismissDragProgress = onDismissDragProgress,
        )
    }
}

@Composable
private fun DownloadsModalHost(
    serverSessionViewModel: ServerSessionViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    listState: LazyListState,
) {
    val activeServerId by serverSessionViewModel.activeServerId.collectAsStateWithLifecycle()
    val downloads by downloadsViewModel.downloads.collectAsStateWithLifecycle()
    val storageStats by downloadsViewModel.storageStats.collectAsStateWithLifecycle()
    val playbackSettings by uiSettingsViewModel.playbackSettings.collectAsStateWithLifecycle()

    DownloadsScreen(
        activeServerId = activeServerId,
        downloads = downloads,
        storageStats = storageStats,
        playbackSettings = playbackSettings,
        onBack = {
            navState.openModal(
                target = navState.downloadsReturnTarget,
                forward = false,
                onRefreshStorageStats = downloadsViewModel::refreshStorageStats,
            )
        },
        onSetOfflineMode = downloadsViewModel::setOfflineMode,
        onSetWifiOnlyDownloads = downloadsViewModel::setWifiOnlyDownloads,
        onSetOfflineQuality = downloadsViewModel::setOfflineDownloadQuality,
        onUpdateCacheQuotaMb = downloadsViewModel::updateStreamCacheQuotaMb,
        onClearStreamCache = downloadsViewModel::clearStreamCache,
        onPauseDownload = downloadsViewModel::pauseDownload,
        onResumeDownload = downloadsViewModel::resumeDownload,
        onRetryDownload = downloadsViewModel::retryDownload,
        onDeleteDownload = downloadsViewModel::deleteDownload,
        onDeleteAllDownloads = downloadsViewModel::deleteAllDownloads,
        listState = listState,
    )
}

@Composable
private fun ServersModalHost(
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navState: AppShellNavigationState,
    listState: LazyListState,
    confirmedLocalFolderRemoval: ConfirmedLocalFolderRemoval?,
) {
    val servers by serverSessionViewModel.servers.collectAsStateWithLifecycle()
    val activeServerId by serverSessionViewModel.activeServerId.collectAsStateWithLifecycle()
    val formState by serverSessionViewModel.formState.collectAsStateWithLifecycle()
    val routeRuntimeStates by serverSessionViewModel.routeRuntimeStates.collectAsStateWithLifecycle()
    val probingServerIds by serverSessionViewModel.probingServerIds.collectAsStateWithLifecycle()
    val isRefreshing by libraryBrowseViewModel.isRefreshing.collectAsStateWithLifecycle()
    val pluginViewModel: PluginSourceViewModel = viewModel()
    val (triggerBackupImport, backupStatusContent) = rememberBackupImportTrigger()

    val handleSaveOutcome: (ServerSaveOutcome, () -> Unit) -> Unit = { outcome, onDoneInScreen ->
        if (outcome.needsLibraryRefresh) {
            libraryBrowseViewModel.refreshActiveLibrary()
        }
        if (outcome.shouldCloseModal) {
            navState.closeModal()
        } else {
            onDoneInScreen()
        }
    }

    ServerManagementScreen(
        servers = servers,
        activeServerId = activeServerId,
        formState = formState,
        onBack = {
            navState.openModal(
                target = navState.serversReturnTarget,
                forward = false,
            )
        },
        onSubmitDraft = { draft, musicFolder, activateImmediately, onDoneInScreen ->
            serverSessionViewModel.submitServerDraft(
                draft = draft,
                musicFolder = musicFolder,
                activateImmediately = activateImmediately,
            ) { outcome ->
                handleSaveOutcome(outcome, onDoneInScreen)
            }
        },
        onConfirmTofuCert = { onDoneInScreen ->
            serverSessionViewModel.confirmPendingTofuCert { outcome ->
                handleSaveOutcome(outcome, onDoneInScreen)
            }
        },
        onDismissTofuCert = serverSessionViewModel::dismissPendingTofuCert,
        onTestDraft = serverSessionViewModel::testServerDraft,
        onClearForm = serverSessionViewModel::clearServerForm,
        onFormInputChanged = serverSessionViewModel::onServerFormInputChanged,
        onLoadMusicFolders = serverSessionViewModel::loadServerMusicFolders,
        onSelectServer = { serverId ->
            serverSessionViewModel.selectServer(serverId)
            navState.closeModal()
        },
        onDeleteServer = serverSessionViewModel::deleteServer,
        onSelectLocalFolder = { folderUri, existingId ->
            serverSessionViewModel.addOrUpdateLocalFolder(
                folderUri = folderUri,
                existingId = existingId,
            ) {
                navState.closeModal()
            }
        },
        onAppendLocalFolder = { folderUri, targetId ->
            serverSessionViewModel.appendLocalFolder(
                folderUri = folderUri,
                targetServerId = targetId,
            )
        },
        onRescanLocalFolder = { server, mode ->
            libraryBrowseViewModel.rescanLocalFolder(server, mode)
        },
        listState = listState,
        routeRuntimeStates = routeRuntimeStates,
        probingServerIds = probingServerIds,
        onUpdateRouteSelection = serverSessionViewModel::updateServerRouteSelection,
        onProbeServerEndpoints = serverSessionViewModel::probeServerEndpoints,
        onProbeDraftEndpoints = serverSessionViewModel::probeDraftEndpoints,
        onPromptEndpointTofu = serverSessionViewModel::promptEndpointTofuConfirmation,
        onRequestServerRemoval = serverSessionViewModel::requestServerRemoval,
        localFoldersProvider = { targetId ->
            val flow = remember(serverSessionViewModel, targetId) {
                serverSessionViewModel.observeLocalFolders(targetId)
            }
            flow.collectAsStateWithLifecycle(initialValue = persistentListOf()).value
        },
        isLocalScanning = isRefreshing,
        onToggleLocalFolderEnabled = { targetId, uri, enabled ->
            serverSessionViewModel.setLocalFolderEnabled(uri, enabled, targetServerId = targetId)
        },
        onRemoveLocalFolder = { targetId, uri ->
            serverSessionViewModel.removeLocalFolder(uri, targetServerId = targetId)
        },
        confirmedLocalFolderRemoval = confirmedLocalFolderRemoval,
        onImportBackup = triggerBackupImport,
        backupStatusContent = backupStatusContent,
        onSetBackgroundCatalogSyncEnabled = serverSessionViewModel::setBackgroundCatalogSyncEnabled,
        pluginViewModel = pluginViewModel,
        onPluginAuthChanged = { pluginServerId ->
            if (libraryBrowseViewModel.nowPlayingPlaybackState.value.currentSong?.serverId == pluginServerId) {
                libraryBrowseViewModel.clearPlaybackError()
            }
            if (pluginServerId == activeServerId) {
                libraryBrowseViewModel.refreshActiveLibrary()
            }
        },
    )
}
