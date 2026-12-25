package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.plugin.PLUGIN_SCRIPT_MIME_TYPES
import com.amplayer.navidrome.ui.plugin.PluginAuthSheet
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginIconBadge
import com.amplayer.navidrome.ui.plugin.PluginImportConfirmDialog
import com.amplayer.navidrome.ui.plugin.PluginImportOrigin
import com.amplayer.navidrome.ui.plugin.PluginImportUiState
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.plugin.PluginUrlImportDialog
import com.amplayer.navidrome.ui.plugin.preferredSetupTab
import com.amplayer.navidrome.ui.server.AddPluginInstanceDialog
import com.amplayer.navidrome.ui.server.LegacyArchitectureUpgradeNoticeCard
import com.amplayer.navidrome.ui.server.buildDefaultMusicFolderInitialUri
import com.amplayer.navidrome.ui.server.displayName
import com.amplayer.navidrome.ui.server.localFolderSummary
import com.amplayer.navidrome.ui.server.rememberLegacyMigrationUiBridge
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.rememberBackupImportTrigger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListSectionHeader

/**
 * First-launch Local-First onboarding destinations presented via [IosParallaxNavHost].
 */
enum class OnboardingStep {
    HUB,
    PLUGIN_IMPORT,
}

internal fun resolveOnboardingStepDirection(
    from: OnboardingStep,
    to: OnboardingStep,
): Boolean = from == OnboardingStep.HUB && to != OnboardingStep.HUB

internal fun canHandleOnboardingSubStepBack(
    step: OnboardingStep,
    isSubmitting: Boolean,
    hasPendingPluginPreview: Boolean,
    isUrlDialogOpen: Boolean,
): Boolean = step != OnboardingStep.HUB &&
    !isSubmitting &&
    !hasPendingPluginPreview &&
    !isUrlDialogOpen

internal fun formatOnboardingSavedServerSubtitle(
    server: ServerConfig,
    localFolderSubtitle: String,
    pluginSubtitle: String,
): String = when {
    server.isLocalFolder -> localFolderSubtitle
    server.isPlugin -> pluginSubtitle
    else -> "${server.username} @ ${server.primaryUrl}"
}

/**
 * Local-First pure host shell onboarding experience shown when no active music source is selected:
 * 1. **WeiloX Real Default Logo** + top-right **Settings** button (language, theme, ADB Test Session)
 * 2. **Add Local Music Folder** (primary CTA targeting `Music/` via SAF)
 * 3. **Import Source Plugin** (`.wlxplugin` / `.zip` / `.js` or URL) with inline multi-instance
 *    creation and mandatory endpoint/credential setup BEFORE activating and leaving Onboarding
 * 4. **Restore Backup** & **Architecture Upgrade Notice** when legacy servers exist
 */
@Composable
fun OnboardingServerScreen(
    savedServers: ImmutableList<ServerConfig>,
    formState: ServerFormUiState,
    onSelectSavedServer: (ServerId) -> Unit,
    onOpenLicenses: () -> Unit,
    onSelectLocalFolder: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    onOpenSettings: (() -> Unit)? = null,
    backupImportContent: (@Composable () -> Unit)? = null,
    pluginViewModel: PluginSourceViewModel? = null,
    initialStep: OnboardingStep = OnboardingStep.HUB,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    val migrationBridge = rememberLegacyMigrationUiBridge()
    val pendingLegacyCount by migrationBridge.pendingLegacyCount.collectAsStateWithLifecycle()
    val busy = formState.isSubmitting
    val formEnabled = ServerFormContract.isFormEnabled(formState)
    val errorVisibility = rememberServerFormErrorVisibility(formState.errorMessage, busy)
    val displayedError = errorVisibility.displayedError(formState.errorMessage)

    var currentStep by rememberSaveable { mutableStateOf(initialStep) }
    var navForward by remember { mutableStateOf(true) }
    var showPluginUrlDialog by rememberSaveable { mutableStateOf(false) }
    var lastImportedEnhancerName by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCreateInstancePkg by remember { mutableStateOf<InstalledPluginPackage?>(null) }
    var isCreatingInstance by remember { mutableStateOf(false) }
    var createInstanceError by remember { mutableStateOf<String?>(null) }
    var setupPluginId by rememberSaveable { mutableStateOf<String?>(null) }
    var setupInitialTab by remember { mutableStateOf<PluginAuthTab?>(null) }

    val pluginImportState = pluginViewModel?.importState?.collectAsStateWithLifecycle()?.value
        ?: PluginImportUiState()
    val installedPlugins = pluginViewModel?.installedPlugins?.collectAsStateWithLifecycle()?.value
        ?: persistentListOf()
    val multiInstancePackages = pluginViewModel?.multiInstancePackages?.collectAsStateWithLifecycle()?.value
        ?: persistentListOf()
    val setupPlugin = remember(setupPluginId, installedPlugins) {
        setupPluginId?.let { id -> installedPlugins.firstOrNull { it.pluginId == id } }
    }

    LaunchedEffect(pluginImportState.pendingPreview) {
        if (pluginImportState.pendingPreview != null) {
            showPluginUrlDialog = false
        }
    }

    val navigateTo: (OnboardingStep) -> Unit = { next ->
        if (next != currentStep) {
            focusManager.clearFocus()
            navForward = resolveOnboardingStepDirection(from = currentStep, to = next)
            currentStep = next
        }
    }

    BackHandler(
        enabled = canHandleOnboardingSubStepBack(
            step = currentStep,
            isSubmitting = busy,
            hasPendingPluginPreview = pluginImportState.pendingPreview != null,
            isUrlDialogOpen = showPluginUrlDialog || pendingCreateInstancePkg != null || setupPlugin != null,
        ),
    ) {
        navigateTo(OnboardingStep.HUB)
    }

    val (triggerBackupImport, backupStatusContent) = if (backupImportContent == null) {
        rememberBackupImportTrigger(key = "onboardingBackup", includeEndpointSummary = true)
    } else {
        null to null
    }

    val localFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            onSelectLocalFolder(treeUri.toString())
        }
    }

    val pluginFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            pluginViewModel?.previewLocalScriptUri(uri)
        }
    }

    val hubListState = rememberLazyListState()
    val pluginImportListState = rememberLazyListState()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgGroupedPrimary)
            .automationTarget("onboarding.root"),
    ) {
        IosParallaxNavHost(
            targetState = currentStep,
            isRootSwitch = false,
            isForward = navForward,
            contentKey = { it.name },
            containerColor = colors.bgGroupedPrimary,
            modifier = Modifier.fillMaxSize(),
        ) { step ->
            when (step) {
                OnboardingStep.HUB -> {
                    RegisterAutomationScrollContainer("onboarding.hub.list", listState = hubListState)
                    OnboardingWelcomeHubPage(
                        uiState = OnboardingHubUiState(
                            savedServers = savedServers,
                            installedPlugins = installedPlugins,
                            multiInstancePackages = multiInstancePackages,
                            pendingLegacyCount = pendingLegacyCount,
                            formEnabled = formEnabled,
                            busy = busy,
                            displayedError = displayedError,
                        ),
                        listState = hubListState,
                        migrationHeader = {
                            LegacyArchitectureUpgradeNoticeCard(
                                bridge = migrationBridge,
                                onExportBackup = { onOpenSettings?.invoke() },
                            )
                        },
                        customBackupContent = backupImportContent,
                        backupStatusContent = backupStatusContent,
                        onOpenSettings = onOpenSettings,
                        onSelectSavedServer = onSelectSavedServer,
                        onSelectLocalFolder = {
                            localFolderLauncher.launch(buildDefaultMusicFolderInitialUri())
                        },
                        onImportPlugin = {
                            pluginViewModel?.clearImportError()
                            navigateTo(OnboardingStep.PLUGIN_IMPORT)
                        },
                        onAddPluginInstance = { pkg ->
                            createInstanceError = null
                            pendingCreateInstancePkg = pkg
                        },
                        onRestoreBackup = { triggerBackupImport?.invoke() },
                        onOpenLicenses = {
                            DebugEventRecorder.log("ONBOARDING", "Open licenses")
                            onOpenLicenses()
                        },
                    )
                }

                OnboardingStep.PLUGIN_IMPORT -> {
                    RegisterAutomationScrollContainer("onboarding.plugin_import.list", listState = pluginImportListState)
                    OnboardingPluginImportPage(
                        pluginRuntimeAvailable = pluginViewModel?.isPluginRuntimeAvailable != false,
                        importState = pluginImportState,
                        lastImportedEnhancerName = lastImportedEnhancerName,
                        listState = pluginImportListState,
                        onBack = { navigateTo(OnboardingStep.HUB) },
                        onImportLocalFile = {
                            pluginViewModel?.clearImportError()
                            pluginFileLauncher.launch(PLUGIN_SCRIPT_MIME_TYPES)
                        },
                        onImportFromUrl = {
                            pluginViewModel?.clearImportError()
                            showPluginUrlDialog = true
                        },
                        onDismissError = { pluginViewModel?.clearImportError() },
                        onDismissEnhancerNotice = { lastImportedEnhancerName = null },
                    )
                }
            }
        }

        if (pluginViewModel != null) {
            PluginUrlImportDialog(
                visible = showPluginUrlDialog,
                isLoading = pluginImportState.isLoading,
                errorMessage = pluginImportState.errorMessage,
                onFetchPreview = pluginViewModel::previewScriptUrl,
                onDismiss = {
                    showPluginUrlDialog = false
                    pluginViewModel.clearImportError()
                },
            )
            PluginImportConfirmDialog(
                preview = pluginImportState.pendingPreview.takeIf { pluginImportState.origin == PluginImportOrigin.STANDARD },
                isConfirming = pluginImportState.isConfirmingInstall,
                errorMessage = pluginImportState.errorMessage.takeIf { pluginImportState.origin == PluginImportOrigin.STANDARD },
                permissionDiff = pluginImportState.pendingPermissionDiff,
                isUpdate = pluginImportState.isPendingUpdate,
                onConfirm = {
                    pluginViewModel.confirmPendingImport(
                        activateIfFirstSource = true,
                        onImportOutcome = { outcome ->
                            when {
                                outcome.multiInstancePackage != null -> {
                                    navigateTo(OnboardingStep.HUB)
                                    createInstanceError = null
                                    pendingCreateInstancePkg = outcome.multiInstancePackage
                                    toastController.showInfo(
                                        context.getString(
                                            R.string.plugin_import_multi_instance_prompt_toast,
                                            outcome.multiInstancePackage.name,
                                        ),
                                    )
                                }
                                outcome.requiresSetup -> {
                                    navigateTo(OnboardingStep.HUB)
                                    setupInitialTab = outcome.preferredSetupTab
                                    setupPluginId = outcome.plugin.pluginId
                                    toastController.showInfo(
                                        context.getString(
                                            R.string.plugin_import_setup_required_toast,
                                            outcome.plugin.name,
                                        ),
                                    )
                                }
                                outcome.plugin.isPrimarySource -> {
                                    toastController.showSuccess(
                                        context.getString(R.string.plugin_import_success, outcome.plugin.name),
                                    )
                                }
                                else -> {
                                    lastImportedEnhancerName = outcome.plugin.name
                                    toastController.showInfo(
                                        context.getString(
                                            R.string.server_onboarding_plugin_enhancer_hint,
                                            outcome.plugin.name,
                                        ),
                                    )
                                }
                            }
                        },
                    )
                },
                onDismiss = pluginViewModel::dismissImportPreview,
            )
            AddPluginInstanceDialog(
                pkg = pendingCreateInstancePkg,
                isCreating = isCreatingInstance,
                errorMessage = createInstanceError,
                onCreate = { packageId, instanceName ->
                    isCreatingInstance = true
                    createInstanceError = null
                    pluginViewModel.createPluginInstance(
                        packageId = packageId,
                        instanceName = instanceName,
                        activateIfFirstSource = false,
                        onCreated = { created ->
                            isCreatingInstance = false
                            pendingCreateInstancePkg = null
                            toastController.showSuccess(
                                context.getString(R.string.plugin_multi_instance_created_toast, created.name),
                            )
                            setupInitialTab = created.preferredSetupTab()
                            setupPluginId = created.pluginId
                        },
                        onError = { err ->
                            isCreatingInstance = false
                            createInstanceError = err
                        },
                    )
                },
                onDismiss = {
                    pendingCreateInstancePkg = null
                    createInstanceError = null
                },
            )
            PluginAuthSheet(
                visible = setupPlugin != null,
                plugin = setupPlugin,
                initialTab = setupInitialTab,
                onDismissRequest = {
                    setupPluginId = null
                    setupInitialTab = null
                },
                onStartQrLogin = pluginViewModel::startQrLogin,
                onPollQrLogin = pluginViewModel::pollQrLogin,
                onSubmitWebAuthCookies = pluginViewModel::submitWebAuthCookies,
                onLoadUserVariables = pluginViewModel::getUserVariables,
                onSaveUserVariables = pluginViewModel::saveUserVariables,
                onRefreshAuthStatus = pluginViewModel::refreshAuthStatus,
                onLogout = pluginViewModel::logoutPlugin,
                onAuthChanged = {
                    val configured = setupPlugin ?: return@PluginAuthSheet
                    setupPluginId = null; setupInitialTab = null
                    pluginViewModel.activatePluginServer(configured)
                },
                occludedTargetPrefix = "onboarding",
            )
        }
    }
}

private data class OnboardingHubUiState(
    val savedServers: ImmutableList<ServerConfig>,
    val installedPlugins: ImmutableList<InstalledPlugin>,
    val multiInstancePackages: ImmutableList<InstalledPluginPackage>,
    val pendingLegacyCount: Int,
    val formEnabled: Boolean,
    val busy: Boolean,
    val displayedError: String?,
)

@Composable
private fun OnboardingWelcomeHubPage(
    uiState: OnboardingHubUiState,
    listState: LazyListState,
    migrationHeader: @Composable () -> Unit,
    customBackupContent: (@Composable () -> Unit)?,
    backupStatusContent: (@Composable () -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    onSelectSavedServer: (ServerId) -> Unit,
    onSelectLocalFolder: () -> Unit,
    onImportPlugin: () -> Unit,
    onAddPluginInstance: (InstalledPluginPackage) -> Unit,
    onRestoreBackup: () -> Unit,
    onOpenLicenses: () -> Unit,
) {
    val savedServers = uiState.savedServers
    val installedPlugins = uiState.installedPlugins
    val multiInstancePackages = uiState.multiInstancePackages
    val formEnabled = uiState.formEnabled
    val busy = uiState.busy
    val displayedError = uiState.displayedError
    val colors = AmTheme.colors
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val pluginAccent = if (colors.isDark) Color(0xFF7D7AFF) else Color(0xFF5856D6)
    val localAccent = if (colors.isDark) Color(0xFFFF9F0A) else Color(0xFFFF9500)
    val backupAccent = if (colors.isDark) Color(0xFF0A84FF) else Color(0xFF007AFF)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgGroupedPrimary),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("onboarding_server_screen")
                .automationTarget("onboarding.hub")
                .background(colors.bgGroupedPrimary),
            contentPadding = PaddingValues(
                start = SettingsSubPageMetrics.HorizontalPadding,
                end = SettingsSubPageMetrics.HorizontalPadding,
                top = statusBarTop + 16.dp,
                bottom = navBottom + SettingsSubPageMetrics.BottomClearanceExtra,
            ),
            verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
        ) {
            item(key = "onboarding_hero") {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp, bottom = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        WeiloXDefaultBrandLogo(size = 76.dp)
                        Text(
                            text = stringResource(R.string.welcome_to_app, stringResource(R.string.app_name)),
                            style = AmTheme.typography.title1.copy(textAlign = TextAlign.Center),
                            color = colors.labelPrimary,
                        )
                        Text(
                            text = stringResource(R.string.server_local_first_add_subtitle),
                            style = AmTheme.typography.subhead.copy(textAlign = TextAlign.Center),
                            color = colors.labelSecondary,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        )
                    }
                    if (onOpenSettings != null) {
                        OnboardingSettingsButton(
                            onClick = onOpenSettings,
                            enabled = !busy,
                            modifier = Modifier.align(Alignment.TopEnd),
                        )
                    }
                }
            }

            if (uiState.pendingLegacyCount > 0) {
                item(key = "onboarding_legacy_migration") {
                    migrationHeader()
                }
            }

            if (savedServers.isNotEmpty()) {
                item(key = "onboarding_saved_section") {
                    val pluginSubtitleText = stringResource(R.string.server_onboarding_plugin_subtitle)
                    val pluginsByServerId = remember(installedPlugins) {
                        installedPlugins.associateBy { it.serverId }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        MochiListSectionHeader(
                            text = stringResource(R.string.server_onboarding_saved_header),
                            color = colors.labelSecondary,
                        )
                        WeiloMochiListCard(animateHeight = false) {
                            savedServers.forEach { server ->
                                val pluginMeta = pluginsByServerId[server.id]
                                val localSubtitle = if (server.isLocalFolder) {
                                    stringResource(
                                        R.string.server_onboarding_local_folder_subtitle,
                                        localFolderSummary(server.primaryUrl),
                                    )
                                } else {
                                    ""
                                }
                                val subtitle = formatOnboardingSavedServerSubtitle(
                                    server = server,
                                    localFolderSubtitle = localSubtitle,
                                    pluginSubtitle = pluginSubtitleText,
                                )
                                val iconSpec = when {
                                    server.isLocalFolder -> WeiloMochiIcons.Folder
                                    server.isPlugin -> WeiloMochiIcons.ExtensionPuzzle
                                    else -> WeiloMochiIcons.Server
                                }
                                val iconTint = when {
                                    server.isLocalFolder -> localAccent
                                    server.isPlugin -> pluginAccent
                                    else -> colors.brandPrimary
                                }
                                OnboardingActionRow(
                                    title = server.displayName(),
                                    subtitle = subtitle,
                                    value = stringResource(R.string.server_onboarding_connect_action),
                                    leading = {
                                        if (server.isPlugin) {
                                            PluginIconBadge(
                                                iconFilePath = pluginMeta?.iconFilePath,
                                                size = 32.dp,
                                                isEnhancer = pluginMeta?.isLxEnhancer == true,
                                                enabled = pluginMeta?.enabled != false,
                                                cacheKeyToken = pluginMeta?.updatedAtEpochMs?.toString(),
                                            )
                                        } else {
                                            OnboardingIconTile(
                                                spec = iconSpec,
                                                tint = iconTint,
                                                selected = true,
                                            )
                                        }
                                    },
                                    enabled = formEnabled,
                                    onClick = { onSelectSavedServer(server.id) },
                                    modifier = Modifier.automationTarget(
                                        id = "onboarding.saved_source",
                                        label = server.displayName(),
                                        entryId = server.id.value,
                                        enabled = formEnabled,
                                        onClick = { onSelectSavedServer(server.id) },
                                    ),
                                )
                            }
                        }
                    }
                }
            }

            item(key = "onboarding_entry_paths") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MochiListSectionHeader(
                        text = stringResource(R.string.server_local_first_add_header),
                        color = colors.labelSecondary,
                    )
                    WeiloMochiListCard(animateHeight = false) {
                        OnboardingActionRow(
                            title = stringResource(R.string.server_onboarding_local_music_title),
                            subtitle = stringResource(R.string.server_onboarding_local_music_subtitle),
                            leading = {
                                OnboardingIconTile(
                                    spec = WeiloMochiIcons.Folder,
                                    tint = localAccent,
                                    selected = true,
                                )
                            },
                            enabled = formEnabled,
                            onClick = onSelectLocalFolder,
                            modifier = Modifier
                                .testTag("onboarding_local_folder_button")
                                .automationTarget("onboarding.local_folder", enabled = formEnabled, onClick = onSelectLocalFolder),
                        )
                        multiInstancePackages.forEach { pkg ->
                            OnboardingActionRow(
                                title = stringResource(R.string.plugin_multi_instance_add_for_package, pkg.name),
                                subtitle = pkg.description?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.plugin_multi_instance_dialog_message),
                                leading = {
                                    OnboardingIconTile(
                                        spec = WeiloMochiIcons.Server,
                                        tint = colors.brandPrimary,
                                        selected = true,
                                    )
                                },
                                enabled = formEnabled,
                                onClick = { onAddPluginInstance(pkg) },
                                modifier = Modifier
                                    .testTag("onboarding_add_instance_${pkg.packageId}")
                                    .automationTarget(
                                        id = "onboarding.add_plugin_instance",
                                        entryId = pkg.packageId,
                                        enabled = formEnabled,
                                        onClick = { onAddPluginInstance(pkg) },
                                    ),
                            )
                        }
                        OnboardingActionRow(
                            title = stringResource(R.string.server_onboarding_import_plugin_title),
                            subtitle = stringResource(R.string.server_onboarding_import_plugin_subtitle),
                            leading = {
                                OnboardingIconTile(
                                    spec = WeiloMochiIcons.ExtensionPuzzle,
                                    tint = pluginAccent,
                                    selected = true,
                                )
                            },
                            enabled = formEnabled,
                            onClick = onImportPlugin,
                            modifier = Modifier
                                .testTag("onboarding_import_plugin_button")
                                .automationTarget("onboarding.import_plugin", enabled = formEnabled, onClick = onImportPlugin),
                        )
                        if (customBackupContent == null) {
                            OnboardingActionRow(
                                title = stringResource(R.string.server_onboarding_restore_backup_title),
                                subtitle = stringResource(R.string.server_onboarding_restore_backup_subtitle),
                                leading = {
                                    OnboardingIconTile(
                                        spec = WeiloMochiIcons.CloudDownload,
                                        tint = backupAccent,
                                        selected = true,
                                    )
                                },
                                enabled = formEnabled,
                                onClick = onRestoreBackup,
                                modifier = Modifier
                                    .testTag("onboarding_backup_import")
                                    .automationTarget("onboarding.restore_backup", enabled = formEnabled, onClick = onRestoreBackup),
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.server_onboarding_local_saf_hint),
                        style = AmTheme.typography.caption1,
                        color = colors.labelSecondary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }
            }

            if (customBackupContent != null) {
                item(key = "onboarding_custom_backup") { customBackupContent() }
            }

            if (busy) {
                item(key = "onboarding_hub_busy") {
                    WeiloMochiTipBanner(
                        title = stringResource(R.string.server_settings_working),
                        tone = WeiloTipBannerTone.Info,
                        icon = { WeiloMochiActivityIndicator(size = 18.dp, color = colors.brandPrimary) },
                    )
                }
            }

            if (displayedError != null) {
                item(key = "onboarding_hub_error") { ServerFormError(displayedError) }
            }

            if (backupStatusContent != null) {
                item(key = "onboarding_backup_status") { backupStatusContent() }
            }

            item(key = "onboarding_footer") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    WeiloMochiButton(
                        onClick = onOpenLicenses,
                        style = MochiButtonStyle.Text,
                        minHeight = 40.dp,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        yieldToScroll = true,
                        modifier = Modifier
                            .testTag("open_licenses_button")
                            .automationTarget("onboarding.licenses", onClick = onOpenLicenses),
                    ) {
                        Text(
                            text = stringResource(R.string.server_onboarding_licenses_footer),
                            style = AmTheme.typography.caption1.copy(
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                            ),
                            color = colors.brandText,
                            maxLines = 2,
                        )
                    }
                }
            }
        }
    }
}
