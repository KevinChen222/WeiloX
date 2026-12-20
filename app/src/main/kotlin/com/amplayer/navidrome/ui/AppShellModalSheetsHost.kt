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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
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
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledMochiSpring
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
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
import com.amplayer.navidrome.ui.navigation.LibraryTitleZoomCoordinateRootRef
import com.amplayer.navidrome.ui.navigation.LibraryTitleZoomFlyingOverlay
import com.amplayer.navidrome.ui.navigation.LibraryTitleZoomKey
import com.amplayer.navidrome.ui.navigation.LibraryTitleZoomMath
import com.amplayer.navidrome.ui.navigation.LibraryTitleZoomSheetShape
import com.amplayer.navidrome.ui.navigation.LibraryTitleZoomSourceHostGeometry
import com.amplayer.navidrome.ui.navigation.LibraryTitleZoomTargetHostGeometry
import com.amplayer.navidrome.ui.navigation.LocalLibraryTitleZoomCoordinateRoot
import com.amplayer.navidrome.ui.navigation.LocalLibraryTitleZoomRegistry
import com.amplayer.navidrome.ui.navigation.libraryTitleZoomCoordinateRoot
import com.amplayer.navidrome.ui.navigation.resolvedFontSizeSp
import ui.feice.mochi.anim.mochiReduceMotion
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.settings.CustomAvatarSettingsSection
import com.amplayer.navidrome.ui.settings.CustomFontSettingsSection
import com.amplayer.navidrome.ui.settings.rememberBackupImportTrigger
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
    val amLargeTitleStyle = AmTheme.typography.largeTitle
    val density = LocalDensity.current
    val statusBarTopPx = WindowInsets.statusBars.getTop(density).toFloat()
    val jellyTimeScale = LocalJellyTimeScale.current
    val reduceMotion = mochiReduceMotion() || rememberReducedMotion()
    val titleZoomRegistry = LocalLibraryTitleZoomRegistry.current
    var modalHostOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var modalHostSizePx by remember { mutableStateOf(Size.Zero) }
    var downloadsZoomSource by remember { mutableStateOf<LibraryTitleZoomSourceHostGeometry?>(null) }
    var downloadsZoomTarget by remember { mutableStateOf<LibraryTitleZoomTargetHostGeometry?>(null) }
    var isDownloadsZoomClosing by remember { mutableStateOf(false) }
    var wasDownloadsOpenedWithTitleZoom by remember { mutableStateOf(false) }
    val readModalExpandFraction = remember(modalProgress) {
        { modalProgress.value.coerceIn(0f, 1f) }
    }

    LaunchedEffect(navState.modalOverlay) {
        settingsDragProgress = 0f
        val effectiveOrigin = if (modalHostSizePx.width > 1f) {
            modalHostOriginInRoot
        } else {
            titleZoomRegistry?.hostOriginInRoot ?: Offset.Zero
        }
        val effectiveSize = if (modalHostSizePx.width > 1f && modalHostSizePx.height > 1f) {
            modalHostSizePx
        } else {
            titleZoomRegistry?.hostViewportSize ?: Size.Zero
        }
        if (navState.modalOverlay != AppShellModalOverlay.NONE) {
            val wasClosed = navState.renderedModalOverlay == AppShellModalOverlay.NONE
            if (
                shouldResetDownloadsScrollOnModalOpen(
                    wasClosed = wasClosed,
                    targetModal = navState.modalOverlay,
                    downloadsReturnTarget = navState.downloadsReturnTarget,
                )
            ) {
                downloadsEntryId += 1L
            }
            val downloadsSource = if (
                (wasClosed || wasDownloadsOpenedWithTitleZoom) &&
                navState.modalOverlay == AppShellModalOverlay.DOWNLOADS &&
                navState.downloadsReturnTarget == AppShellModalOverlay.NONE &&
                !reduceMotion &&
                titleZoomRegistry != null &&
                effectiveSize.width > 1f &&
                effectiveSize.height > 1f
            ) {
                titleZoomRegistry.resolveSourceInHost(
                    key = LibraryTitleZoomKey.Downloads,
                    expectedParentRoute = BrowseRoute.TabRoot,
                    hostOriginInRoot = effectiveOrigin,
                    hostWidthPx = effectiveSize.width,
                    hostHeightPx = effectiveSize.height,
                    requirePendingTap = wasClosed,
                )
            } else {
                null
            }

            if (downloadsSource != null && titleZoomRegistry != null) {
                downloadsZoomSource = downloadsSource
                downloadsZoomTarget = null
                isDownloadsZoomClosing = false
                wasDownloadsOpenedWithTitleZoom = true
                titleZoomRegistry.beginFlight(
                    source = downloadsSource,
                    target = null,
                    isClosing = false,
                    readExpandFraction = readModalExpandFraction,
                )
            } else {
                if (navState.modalOverlay != AppShellModalOverlay.DOWNLOADS) {
                    wasDownloadsOpenedWithTitleZoom = false
                }
                downloadsZoomSource = null
                downloadsZoomTarget = null
                isDownloadsZoomClosing = false
                if (titleZoomRegistry?.activeFlightKey == LibraryTitleZoomKey.Downloads) {
                    titleZoomRegistry.clearFlight()
                }
            }

            navState.renderedModalOverlay = navState.modalOverlay
            if (wasClosed) {
                // Allow 1 frame for initial Settings/Downloads layout measurement before starting
                // the GPU translationY/alpha glide so opening never drops frame 0.
                withFrameNanos { }
            }
            modalProgress.animateTo(
                targetValue = 1f,
                animationSpec = if (downloadsSource != null) {
                    LibraryTitleZoomMath.openSpringSpec(jellyTimeScale)
                } else {
                    modalPresentSpring
                },
            )
            if (downloadsSource != null) {
                downloadsZoomSource = null
                downloadsZoomTarget = null
                isDownloadsZoomClosing = false
                if (titleZoomRegistry?.activeFlightKey == LibraryTitleZoomKey.Downloads) {
                    titleZoomRegistry.clearFlight()
                }
            }
        } else if (navState.renderedModalOverlay != AppShellModalOverlay.NONE) {
            val closingDownloadsSource = if (
                navState.renderedModalOverlay == AppShellModalOverlay.DOWNLOADS &&
                wasDownloadsOpenedWithTitleZoom &&
                navState.downloadsReturnTarget == AppShellModalOverlay.NONE &&
                !reduceMotion &&
                titleZoomRegistry != null &&
                effectiveSize.width > 1f &&
                effectiveSize.height > 1f
            ) {
                titleZoomRegistry.resolveSourceInHost(
                    key = LibraryTitleZoomKey.Downloads,
                    expectedParentRoute = BrowseRoute.TabRoot,
                    hostOriginInRoot = effectiveOrigin,
                    hostWidthPx = effectiveSize.width,
                    hostHeightPx = effectiveSize.height,
                    requirePendingTap = false,
                )
            } else {
                null
            }
            if (closingDownloadsSource != null && titleZoomRegistry != null) {
                val closingTarget = titleZoomRegistry.resolveTargetInHost(
                    key = LibraryTitleZoomKey.Downloads,
                    hostOriginInRoot = effectiveOrigin,
                    hostWidthPx = effectiveSize.width,
                    hostHeightPx = effectiveSize.height,
                    preferVisibleForClose = true,
                    statusBarTopPx = statusBarTopPx,
                )
                downloadsZoomSource = closingDownloadsSource
                downloadsZoomTarget = closingTarget
                isDownloadsZoomClosing = true
                titleZoomRegistry.beginFlight(
                    source = closingDownloadsSource,
                    target = closingTarget,
                    isClosing = true,
                    readExpandFraction = readModalExpandFraction,
                )
            }
            modalProgress.animateTo(
                targetValue = 0f,
                animationSpec = if (closingDownloadsSource != null) {
                    LibraryTitleZoomMath.closeSpringSpec(jellyTimeScale)
                } else {
                    modalDismissSpring
                },
            )
            navState.renderedModalOverlay = AppShellModalOverlay.NONE
            downloadsZoomSource = null
            downloadsZoomTarget = null
            isDownloadsZoomClosing = false
            wasDownloadsOpenedWithTitleZoom = false
            if (titleZoomRegistry?.activeFlightKey == LibraryTitleZoomKey.Downloads) {
                titleZoomRegistry.clearFlight()
            }
        }
    }

    DisposableEffect(titleZoomRegistry) {
        onDispose {
            if (titleZoomRegistry?.activeFlightKey == LibraryTitleZoomKey.Downloads) {
                titleZoomRegistry.clearFlight()
            }
        }
    }

    var lastConfirmedFolderRemoval by remember { mutableStateOf<ConfirmedLocalFolderRemoval?>(null) }
    var nextFolderRemovalId by remember { mutableLongStateOf(0L) }
    val modalBackdrop = rememberLiquidBackdrop()
    val modalBackdropTracker = rememberModalBackdropDemandTracker()
    val hasRenderedModal = navState.renderedModalOverlay != AppShellModalOverlay.NONE
    val isSettledModalOccluding by remember(navState, modalProgress) {
        derivedStateOf {
            navState.modalOverlay != AppShellModalOverlay.NONE &&
                navState.renderedModalOverlay != AppShellModalOverlay.NONE &&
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

            val activeDownloadsZoom = downloadsZoomSource
            val modalCoordRootRef = remember { LibraryTitleZoomCoordinateRootRef() }
            val fallbackDownloadsTarget = remember(
                activeDownloadsZoom,
                downloadsZoomTarget,
                statusBarTopPx,
                modalHostSizePx,
                density,
                amLargeTitleStyle,
                amColors.labelPrimary,
            ) {
                downloadsZoomTarget ?: activeDownloadsZoom?.let { src ->
                    val widthPx = modalHostSizePx.width.takeIf { it > 1f }
                        ?: titleZoomRegistry?.hostViewportSize?.width?.takeIf { it > 1f }
                        ?: with(density) { 412.dp.toPx() }
                    LibraryTitleZoomTargetHostGeometry(
                        key = LibraryTitleZoomKey.Downloads,
                        label = src.payload.label,
                        titleRectInHost = LibraryTitleZoomMath.predictDefaultTargetTitleRect(
                            statusBarTopPx = statusBarTopPx,
                            hostWidthPx = widthPx,
                            densityPxPerDp = density.density,
                            fontScale = density.fontScale,
                        ),
                        textStyle = amLargeTitleStyle,
                        textColor = amColors.labelPrimary,
                        isInlineTopBarTitle = false,
                    )
                }
            }
            val effectiveHostHeightPx = modalHostSizePx.height.takeIf { it > 1f }
                ?: titleZoomRegistry?.hostViewportSize?.height?.takeIf { it > 1f }
                ?: with(density) { 900.dp.toPx() }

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
                if (activeDownloadsZoom != null && fallbackDownloadsTarget != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawBehind {
                                val currentSource = titleZoomRegistry?.resolveLiveSourceGeometry(activeDownloadsZoom)
                                    ?: activeDownloadsZoom
                                val currentTarget = titleZoomRegistry?.resolveLiveTargetGeometry(fallbackDownloadsTarget)
                                    ?: fallbackDownloadsTarget
                                val frame = LibraryTitleZoomMath.computeFrame(
                                    expandFraction = readModalExpandFraction(),
                                    isClosing = isDownloadsZoomClosing,
                                    dissolveAlpha = 1f,
                                    reduceMotion = false,
                                    sourceTitleRect = currentSource.titleRectInHost,
                                    sourceIconRect = currentSource.iconRectInHost,
                                    targetTitleRect = currentTarget.titleRectInHost,
                                    sourceFontSizeSp = currentSource.payload.textStyle.resolvedFontSizeSp(19f),
                                    targetFontSizeSp = currentTarget.textStyle.resolvedFontSizeSp(
                                        if (currentTarget.isInlineTopBarTitle) 17f else 34f,
                                    ),
                                    hostHeightPx = effectiveHostHeightPx,
                                    topChromeBottomInHostPx = currentSource.topChromeBottomInHostPx,
                                    isSameLabel = currentSource.payload.label == currentTarget.label,
                                    isDarkTheme = amColors.isDark,
                                )
                                if (frame.parentUnderlayScrimAlpha > 0.001f) {
                                    drawRect(Color.Black.copy(alpha = frame.parentUnderlayScrimAlpha))
                                }
                                if (frame.destinationCanvasAlpha > 0.001f) {
                                    drawRect(amColors.bgGroupedPrimary.copy(alpha = frame.destinationCanvasAlpha))
                                }
                            },
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val baseScrim = if (amColors.isDark) 0.52f else 0.34f
                                val dragFade = 1f - settingsDragProgress.coerceIn(0f, 1f) * 0.75f
                                alpha = (modalProgress.value.coerceIn(0f, 1f) * baseScrim * dragFade)
                                    .coerceIn(0f, 1f)
                            }
                            .background(Color.Black),
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = modalProgress.value.coerceIn(0f, 1f)
                            if (activeDownloadsZoom != null && fallbackDownloadsTarget != null) {
                                val currentSource = titleZoomRegistry?.resolveLiveSourceGeometry(activeDownloadsZoom)
                                    ?: activeDownloadsZoom
                                val currentTarget = titleZoomRegistry?.resolveLiveTargetGeometry(fallbackDownloadsTarget)
                                    ?: fallbackDownloadsTarget
                                val frame = LibraryTitleZoomMath.computeFrame(
                                    expandFraction = p,
                                    isClosing = isDownloadsZoomClosing,
                                    dissolveAlpha = 1f,
                                    reduceMotion = false,
                                    sourceTitleRect = currentSource.titleRectInHost,
                                    sourceIconRect = currentSource.iconRectInHost,
                                    targetTitleRect = currentTarget.titleRectInHost,
                                    sourceFontSizeSp = currentSource.payload.textStyle.resolvedFontSizeSp(19f),
                                    targetFontSizeSp = currentTarget.textStyle.resolvedFontSizeSp(
                                        if (currentTarget.isInlineTopBarTitle) 17f else 34f,
                                    ),
                                    hostHeightPx = effectiveHostHeightPx,
                                    topChromeBottomInHostPx = currentSource.topChromeBottomInHostPx,
                                    isSameLabel = currentSource.payload.label == currentTarget.label,
                                    isDarkTheme = amColors.isDark,
                                )
                                transformOrigin = TransformOrigin(0.5f, frame.destinationPivotYFraction)
                                translationY = frame.destinationContentTranslationY
                                scaleX = frame.destinationContentScale
                                scaleY = frame.destinationContentScale
                                alpha = frame.destinationContentAlpha
                                val cornerPx = frame.destinationCornerDp.dp.toPx()
                                if (cornerPx > 0.5f && frame.destinationContentAlpha > 0.001f) {
                                    shape = LibraryTitleZoomSheetShape(cornerPx)
                                    clip = true
                                } else {
                                    clip = false
                                }
                            } else {
                                transformOrigin = TransformOrigin.Center
                                translationY = lerp(size.height * 0.065f, 0f, p)
                                scaleX = 1f
                                scaleY = 1f
                                alpha = (p * 1.6f).coerceIn(0f, 1f)
                                clip = false
                            }
                        }
                        .libraryTitleZoomCoordinateRoot(modalCoordRootRef)
                        .then(modalDismissPointerGuard),
                ) {
                    CompositionLocalProvider(
                        LocalLiquidBackdrop provides modalBackdrop,
                        LocalLibraryTitleZoomCoordinateRoot provides modalCoordRootRef,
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
                                            confirmedLocalFolderRemoval = lastConfirmedFolderRemoval,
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

                if (activeDownloadsZoom != null && fallbackDownloadsTarget != null) {
                    LibraryTitleZoomFlyingOverlay(
                        initialSource = activeDownloadsZoom,
                        fallbackTarget = fallbackDownloadsTarget,
                        isClosing = isDownloadsZoomClosing,
                        reduceMotion = false,
                        hostHeightPx = effectiveHostHeightPx,
                        readExpandFraction = readModalExpandFraction,
                        readDissolveAlpha = { 1f },
                        liveSourceProvider = {
                            titleZoomRegistry?.resolveLiveSourceGeometry(activeDownloadsZoom)
                                ?: activeDownloadsZoom
                        },
                        liveTargetProvider = {
                            titleZoomRegistry?.resolveLiveTargetGeometry(fallbackDownloadsTarget)
                                ?: fallbackDownloadsTarget
                        },
                    )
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
    confirmedLocalFolderRemoval: ConfirmedLocalFolderRemoval?,
    onDismissDragProgress: (Float) -> Unit = {},
) {
    val activeServer by serverSessionViewModel.activeServer.collectAsStateWithLifecycle()
    val servers by serverSessionViewModel.servers.collectAsStateWithLifecycle()
    val routeRuntimeStates by serverSessionViewModel.routeRuntimeStates.collectAsStateWithLifecycle()
    val localFolders by serverSessionViewModel.activeLocalFolders.collectAsStateWithLifecycle()
    val isRefreshing by libraryBrowseViewModel.isRefreshing.collectAsStateWithLifecycle()
    val uiPrefs by uiSettingsViewModel.uiPrefs.collectAsStateWithLifecycle()
    val themeMode by uiSettingsViewModel.themeMode.collectAsStateWithLifecycle()
    val glassTier by uiSettingsViewModel.glassTier.collectAsStateWithLifecycle()
    val glassBlurStrength by uiSettingsViewModel.glassBlurStrength.collectAsStateWithLifecycle()
    val playbackSettings by uiSettingsViewModel.playbackSettings.collectAsStateWithLifecycle()
    val lyricsPreferences by lyricsViewModel.preferences.collectAsStateWithLifecycle()
    val storageStats by downloadsViewModel.storageStats.collectAsStateWithLifecycle()

    LaunchedEffect(downloadsViewModel) {
        downloadsViewModel.clearStorageFeedback()
        downloadsViewModel.refreshStorageStats()
    }
    SettingsCenterScreen(
        onRefreshStorageStats = downloadsViewModel::refreshStorageStats,
        activeServer = activeServer,
        serverCount = servers.size,
        themeMode = themeMode,
        glassTier = glassTier,
        glassBlurStrength = glassBlurStrength,
        avatarSection = { CustomAvatarSettingsSection(viewModel = uiSettingsViewModel) },
        fontSection = { CustomFontSettingsSection(viewModel = uiSettingsViewModel) },
        playbackSettings = playbackSettings,
        lyricsPreferences = lyricsPreferences,
        storageStats = storageStats,
        otherCacheLimitMb = uiPrefs.otherCacheLimitMb,
        cacheRefreshPreset = uiPrefs.cacheRefreshPreset,
        onBack = {
            navState.closeModal()
            libraryBrowseViewModel.ensureListenNowLoaded()
        },
        onSelectThemeMode = uiSettingsViewModel::setThemeMode,
        onSelectGlassTier = uiSettingsViewModel::setGlassTier,
        onSetGlassBlurStrength = uiSettingsViewModel::setGlassBlurStrength,
        onUpdateWifiProfile = uiSettingsViewModel::updateWifiProfile,
        onUpdateCellularProfile = uiSettingsViewModel::updateCellularProfile,
        onUpdateStreamingQualityCeiling = uiSettingsViewModel::updateStreamingQualityCeiling,
        onUpdateReplayGainMode = uiSettingsViewModel::updateReplayGainMode,
        onUpdateReplayGainPreAmpDb = uiSettingsViewModel::updateReplayGainPreAmpDb,
        onUpdateCrossfadeDurationSec = uiSettingsViewModel::updateCrossfadeDurationSec,
        onUpdateCrossfadeMode = uiSettingsViewModel::updateCrossfadeMode,
        onDirectBypass = uiSettingsViewModel::setDirectBypass,
        onSetLyricsShowTranslation = lyricsViewModel::setShowTranslation,
        onSetLyricsShowRomanization = lyricsViewModel::setShowRomanization,
        onSetLyricsInactiveLineBlurEnabled = lyricsViewModel::setInactiveLineBlurEnabled,
        onSetLyricsKeepScreenOn = lyricsViewModel::setKeepScreenOn,
        onSetLyricsEnableLrcLib = lyricsViewModel::setEnableLrcLib,
        onSetLyricsEnableAmllTtmlDb = lyricsViewModel::setEnableAmllTtmlDb,
        onSetOfflineMode = downloadsViewModel::setOfflineMode,
        onSetStatusBarLyricsEnabled = downloadsViewModel::setStatusBarLyricsEnabled,
        onSetLockscreenLyricsEnabled = downloadsViewModel::setLockscreenLyricsEnabled,
        onUpdateStreamCacheQuotaMb = downloadsViewModel::updateStreamCacheQuotaMb,
        onClearStreamCache = downloadsViewModel::clearStreamCache,
        onUpdateOtherCacheQuotaMb = downloadsViewModel::updateOtherCacheQuotaMb,
        onClearOtherCache = downloadsViewModel::clearOtherCache,
        onSelectCacheRefreshPreset = uiSettingsViewModel::setCacheRefreshPreset,
        onOpenDownloads = {
            navState.openDownloadsFrom(
                returnTarget = AppShellModalOverlay.SETTINGS,
                onRefreshStorageStats = downloadsViewModel::refreshStorageStats,
            )
        },
        localFolders = localFolders,
        isLocalScanning = isRefreshing,
        onAddLocalFolder = { folderUri -> serverSessionViewModel.appendLocalFolder(folderUri) },
        onToggleLocalFolderEnabled = serverSessionViewModel::setLocalFolderEnabled,
        onRemoveLocalFolder = serverSessionViewModel::removeLocalFolder,
        onRescanActiveLocalFolder = libraryBrowseViewModel::rescanActiveLocalFolder,
        onOpenServerManager = { navState.openServersFrom(AppShellModalOverlay.SETTINGS) },
        onOpenLicenses = { navState.openModal(AppShellModalOverlay.LICENSES, forward = true) },
        onSignOut = serverSessionViewModel::signOutActiveServer,
        listState = listState,
        confirmedLocalFolderRemoval = confirmedLocalFolderRemoval,
        activeRouteRuntime = activeServer?.let { routeRuntimeStates[it.id] },
        onUpdateOutputBackendPreference = uiSettingsViewModel::updateOutputBackendPreference,
        onUpdateBufferProfile = uiSettingsViewModel::updateBufferProfile,
        onUpdateDsdOutputMode = uiSettingsViewModel::updateDsdOutputMode,
        onUpdateDspSettings = uiSettingsViewModel::updateDspSettings,
        onSetPerDeviceProfilesEnabled = uiSettingsViewModel::setPerDeviceProfilesEnabled,
        onUpdatePerDeviceProfile = uiSettingsViewModel::updatePerDeviceProfile,
        onSetBackgroundCatalogSyncEnabled = serverSessionViewModel::setBackgroundCatalogSyncEnabled,
        onRebuildCatalogIndex = libraryBrowseViewModel::rebuildActiveServerCatalogIndex,
        showBackdropScrim = false,
        onDismissDragProgress = onDismissDragProgress,
        swipeRightAction = uiPrefs.swipeRightAction,
        swipeLeftAction = uiPrefs.swipeLeftAction,
        onSelectSwipeRightAction = uiSettingsViewModel::setSwipeRightAction,
        onSelectSwipeLeftAction = uiSettingsViewModel::setSwipeLeftAction,
        homeSectionOrder = uiPrefs.orderedHomeSections,
        hiddenHomeSections = uiPrefs.hiddenHomeSections,
        onToggleHomeSection = uiSettingsViewModel::toggleHomeSection,
        onSetHomeSectionOrder = uiSettingsViewModel::setHomeSectionOrder,
        onResetHomeSectionsToDefault = uiSettingsViewModel::resetHomeSectionsToDefault,
        cloudQueueSyncEnabled = uiPrefs.cloudQueueSyncEnabled,
        cloudQueueAutoResumeEnabled = uiPrefs.cloudQueueAutoResumeEnabled,
        onSetCloudQueueSyncEnabled = uiSettingsViewModel::setCloudQueueSyncEnabled,
        onSetCloudQueueAutoResumeEnabled = uiSettingsViewModel::setCloudQueueAutoResumeEnabled,
        predictiveBackEnabled = uiPrefs.predictiveBackEnabled,
        onSetPredictiveBackEnabled = uiSettingsViewModel::setPredictiveBackEnabled,
        pinnedBottomBarTabs = uiPrefs.pinnedBottomBarTabs,
        onTogglePinnedBottomBarTab = uiSettingsViewModel::togglePinnedBottomBarTab,
        onSetPinnedBottomBarTabs = uiSettingsViewModel::setPinnedBottomBarTabs,
        onResetPinnedBottomBarTabs = uiSettingsViewModel::resetPinnedBottomBarTabs,
        includePrereleaseUpdates = uiPrefs.includePrereleaseUpdates,
        onSetIncludePrereleaseUpdates = uiSettingsViewModel::setIncludePrereleaseUpdates,
    )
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
        onRescanLocalFolder = { server ->
            libraryBrowseViewModel.rescanLocalFolder(server)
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
