package com.amplayer.navidrome.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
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
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.ui.downloads.DownloadsScreen
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.local.ConfirmedLocalFolderRemoval
import com.amplayer.navidrome.ui.lyrics.LyricsViewModel
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.settings.CustomAvatarSettingsSection
import com.amplayer.navidrome.ui.settings.CustomFontSettingsSection
import com.amplayer.navidrome.ui.settings.rememberBackupImportTrigger
import kotlinx.collections.immutable.persistentListOf

/**
 * Layer 1.5 GPU-cheap modal overlay host (Settings / Downloads / Servers / Licenses).
 *
 * Stays mounted so list scroll states survive modal dismissal/re-entry pixel-for-pixel, while
 * keeping all Settings/Downloads/Servers ViewModel subscriptions strictly inside their own modal
 * child hosts so background download progress ticks never recompose the browse tree.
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
    // Remembered outside the conditional branch so closing & reopening Settings/Downloads/Servers
    // preserves exact scroll offset.
    val settingsListState = rememberLazyListState()
    val serverListState = rememberLazyListState()
    val downloadsListState = rememberLazyListState()
    val licensesListState = rememberLazyListState()
    val modalProgress = remember { Animatable(0f) }
    val modalPresentSpring = rememberScaledMochiSpring(AmMotion.Present)
    val modalDismissSpring = rememberScaledMochiSpring(AmMotion.Settle)
    var settingsDragProgress by remember { mutableFloatStateOf(0f) }
    val amColors = AmTheme.colors

    LaunchedEffect(navState.modalOverlay) {
        settingsDragProgress = 0f
        if (navState.modalOverlay != AppShellModalOverlay.NONE) {
            val wasClosed = navState.renderedModalOverlay == AppShellModalOverlay.NONE
            navState.renderedModalOverlay = navState.modalOverlay
            if (wasClosed) {
                // Allow 1 frame for initial Settings/Downloads layout measurement before starting
                // the GPU translationY/alpha glide so opening never drops frame 0.
                withFrameNanos { }
            }
            modalProgress.animateTo(
                targetValue = 1f,
                animationSpec = modalPresentSpring,
            )
        } else if (navState.renderedModalOverlay != AppShellModalOverlay.NONE) {
            modalProgress.animateTo(
                targetValue = 0f,
                animationSpec = modalDismissSpring,
            )
            navState.renderedModalOverlay = AppShellModalOverlay.NONE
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

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .liquidGlassSource(
                        backdrop = modalBackdrop,
                        enabled = confirmationVisible || modalBackdropTracker.isActive,
                    ),
            ) {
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

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = modalProgress.value.coerceIn(0f, 1f)
                            translationY = lerp(size.height * 0.065f, 0f, p)
                            alpha = (p * 1.6f).coerceIn(0f, 1f)
                        }
                        .then(modalDismissPointerGuard),
                ) {
                    CompositionLocalProvider(LocalLiquidBackdrop provides modalBackdrop) {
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
                                        DownloadsModalHost(
                                            serverSessionViewModel = serverSessionViewModel,
                                            uiSettingsViewModel = uiSettingsViewModel,
                                            downloadsViewModel = downloadsViewModel,
                                            navState = navState,
                                            listState = downloadsListState,
                                        )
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
