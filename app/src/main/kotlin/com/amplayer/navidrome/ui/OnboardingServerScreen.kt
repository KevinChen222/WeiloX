package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconSpec
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.plugin.PLUGIN_SCRIPT_MIME_TYPES
import com.amplayer.navidrome.ui.plugin.PluginIconBadge
import com.amplayer.navidrome.ui.plugin.PluginImportConfirmDialog
import com.amplayer.navidrome.ui.plugin.PluginImportOrigin
import com.amplayer.navidrome.ui.plugin.PluginImportUiState
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.plugin.PluginUrlImportDialog
import com.amplayer.navidrome.ui.server.ServerEndpointDraft
import com.amplayer.navidrome.ui.server.ServerEndpointDraftLogic
import com.amplayer.navidrome.ui.server.ServerEndpointsEditorSection
import com.amplayer.navidrome.ui.server.displayName
import com.amplayer.navidrome.ui.server.localFolderSummary
import com.amplayer.navidrome.ui.settings.SettingsSubPageFloatingHeader
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.computeSettingsSubPageTopClearance
import com.amplayer.navidrome.ui.settings.rememberBackupImportTrigger
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiRoundedRectangle

/**
 * First-launch onboarding destinations presented via [IosParallaxNavHost].
 */
enum class OnboardingStep {
    HUB,
    SUBSONIC_SERVER,
    PLUGIN_IMPORT,
}

/**
 * Returns `true` when navigating from [from] to [to] represents a forward push away from
 * [OnboardingStep.HUB], and `false` when popping back to [OnboardingStep.HUB].
 */
internal fun resolveOnboardingStepDirection(
    from: OnboardingStep,
    to: OnboardingStep,
): Boolean = from == OnboardingStep.HUB && to != OnboardingStep.HUB

/**
 * Returns `true` when system Back on [OnboardingServerScreen] should pop from a sub-step back to
 * [OnboardingStep.HUB] without interfering with active modal dialogs or in-flight submissions.
 */
internal fun canHandleOnboardingSubStepBack(
    step: OnboardingStep,
    isSubmitting: Boolean,
    hasPendingPluginPreview: Boolean,
    isUrlDialogOpen: Boolean,
): Boolean = step != OnboardingStep.HUB &&
    !isSubmitting &&
    !hasPendingPluginPreview &&
    !isUrlDialogOpen

/**
 * Formats the saved-source subtitle cleanly across Subsonic, Local Folder, and Plugin sources so
 * signed-out plugins never display malformed `" @ "` credentials.
 */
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
 * First-launch Mochi iOS 26 / Liquid Glass onboarding experience shown whenever no active music
 * source is selected.
 *
 * Presents all four first-class entry paths immediately on [OnboardingStep.HUB] with zero dead
 * ends:
 * 1. **Connect Music Server** (Navidrome / OpenSubsonic) -> pushes [OnboardingStep.SUBSONIC_SERVER]
 *    with the identical multi-route editor shared with [AddServerScreen].
 * 2. **Import Audio Source Plugin** (`.zip` package, `.js` script, or HTTPS URL) -> pushes
 *    [OnboardingStep.PLUGIN_IMPORT], runs isolated sandbox preview + clean-room confirmation, and
 *    activates `plugin:<id>` directly into the main app shell.
 * 3. **Scan Local Music** -> launches SAF document tree picker and activates the local library.
 * 4. **Restore from Backup** -> launches Backup v5 selectable category restore.
 */
@Composable
fun OnboardingServerScreen(
    savedServers: ImmutableList<ServerConfig>,
    formState: ServerFormUiState,
    onSubmitDraft: (ServerDraft) -> Unit,
    onSelectSavedServer: (ServerId) -> Unit,
    onConfirmTofuCert: () -> Unit,
    onDismissTofuCert: () -> Unit,
    onOpenLicenses: () -> Unit,
    onSelectLocalFolder: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    onInputChanged: () -> Unit = {},
    backupImportContent: (@Composable () -> Unit)? = null,
    onProbeDraftEndpoints: (ServerDraft, String?) -> Unit = { _, _ -> },
    onPromptEndpointTofu: (ServerDraft, String, String, EndpointHealthSnapshot, ServerId?) -> Unit = { _, _, _, _, _ -> },
    pluginViewModel: PluginSourceViewModel? = null,
    initialStep: OnboardingStep = OnboardingStep.HUB,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    val busy = formState.isSubmitting
    val formEnabled = ServerFormContract.isFormEnabled(formState)
    val errorVisibility = rememberServerFormErrorVisibility(formState.errorMessage, busy)
    val displayedError = errorVisibility.displayedError(formState.errorMessage)
    val notifyInputEdited = {
        errorVisibility.dismiss()
        onInputChanged()
    }

    var currentStep by rememberSaveable { mutableStateOf(initialStep) }
    var navForward by remember { mutableStateOf(true) }
    var showPluginUrlDialog by rememberSaveable { mutableStateOf(false) }
    var lastImportedEnhancerName by rememberSaveable { mutableStateOf<String?>(null) }

    val pluginImportState = pluginViewModel?.importState?.collectAsStateWithLifecycle()?.value
        ?: PluginImportUiState()
    val installedPlugins = pluginViewModel?.installedPlugins?.collectAsStateWithLifecycle()?.value
        ?: persistentListOf()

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
            isUrlDialogOpen = showPluginUrlDialog,
        ),
    ) {
        navigateTo(OnboardingStep.HUB)
    }

    // Register SAF launchers at screen root so sub-page transitions never unregister callbacks.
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

    var name by rememberSaveable { mutableStateOf("Home Navidrome") }
    var endpoints by remember { mutableStateOf(ServerEndpointDraftLogic.initialDraftsFor(null)) }
    var expandedEndpointIds by remember {
        mutableStateOf(setOf(ServerEndpointDraftLogic.initialDraftsFor(null).first().id))
    }
    var routeMode by rememberSaveable { mutableStateOf(EndpointRouteMode.AUTO) }
    var preferredEndpointId by rememberSaveable { mutableStateOf<String?>(null) }
    var showMinEnabledHint by remember { mutableStateOf(false) }
    var username by rememberSaveable { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var authMode by rememberSaveable { mutableStateOf(AuthMode.SUBSONIC_TOKEN_SALT) }

    LaunchedEffect(formState.acceptedTestPin, formState.acceptedTestPinEndpointId) {
        val pin = formState.acceptedTestPin ?: return@LaunchedEffect
        val targetId = formState.acceptedTestPinEndpointId ?: return@LaunchedEffect
        endpoints = endpoints.map { ep ->
            if (ep.id == targetId) {
                ep.copy(tlsMode = EndpointTlsMode.PINNED_SHA256, pinnedCertSha256 = pin)
            } else {
                ep
            }
        }
    }

    fun buildOnboardingDraft(): ServerDraft = ServerEndpointDraftLogic.buildServerDraft(
        existingServer = null,
        name = name,
        endpoints = endpoints,
        routeMode = routeMode,
        preferredEndpointId = preferredEndpointId,
        username = username,
        secret = secret,
        authMode = authMode,
        acceptedTestPin = formState.acceptedTestPin,
        acceptedTestPinEndpointId = formState.acceptedTestPinEndpointId,
    )

    val hubListState = rememberLazyListState()
    val serverFormListState = rememberLazyListState()
    val pluginImportListState = rememberLazyListState()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgGroupedPrimary),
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
                    OnboardingWelcomeHubPage(
                        savedServers = savedServers,
                        installedPlugins = installedPlugins,
                        formEnabled = formEnabled,
                        busy = busy,
                        displayedError = displayedError,
                        listState = hubListState,
                        customBackupContent = backupImportContent,
                        backupStatusContent = backupStatusContent,
                        onSelectSavedServer = onSelectSavedServer,
                        onConnectServer = { navigateTo(OnboardingStep.SUBSONIC_SERVER) },
                        onImportPlugin = {
                            pluginViewModel?.clearImportError()
                            navigateTo(OnboardingStep.PLUGIN_IMPORT)
                        },
                        onSelectLocalFolder = { localFolderLauncher.launch(null) },
                        onRestoreBackup = { triggerBackupImport?.invoke() },
                        onOpenLicenses = {
                            DebugEventRecorder.log("ONBOARDING", "Open licenses")
                            onOpenLicenses()
                        },
                    )
                }

                OnboardingStep.SUBSONIC_SERVER -> {
                    OnboardingSubsonicServerPage(
                        name = name,
                        onNameChange = { name = it },
                        endpoints = endpoints,
                        expandedEndpointIds = expandedEndpointIds,
                        routeMode = routeMode,
                        preferredEndpointId = preferredEndpointId,
                        endpointHealth = formState.draftEndpointHealth,
                        isProbingEndpoints = formState.isProbingEndpoints,
                        showMinEnabledHint = showMinEnabledHint,
                        username = username,
                        onUsernameChange = { username = it },
                        authMode = authMode,
                        onAuthModeChange = { authMode = it },
                        secret = secret,
                        onSecretChange = { secret = it },
                        busy = busy,
                        formEnabled = formEnabled,
                        displayedError = displayedError,
                        listState = serverFormListState,
                        onBack = { navigateTo(OnboardingStep.HUB) },
                        onAnyInputEdited = notifyInputEdited,
                        onToggleExpanded = { epId ->
                            expandedEndpointIds = if (epId in expandedEndpointIds) {
                                expandedEndpointIds - epId
                            } else {
                                expandedEndpointIds + epId
                            }
                        },
                        onUpdateEndpoint = { idx, updated ->
                            endpoints = endpoints.toMutableList().apply { set(idx, updated) }
                            showMinEnabledHint = false
                            notifyInputEdited()
                        },
                        onToggleEndpointEnabled = { idx, nextEnabled ->
                            if (!nextEnabled && !ServerEndpointDraftLogic.canDisable(endpoints, idx)) {
                                showMinEnabledHint = true
                            } else {
                                showMinEnabledHint = false
                                val nextList = endpoints.toMutableList().apply {
                                    set(idx, get(idx).copy(enabled = nextEnabled))
                                }
                                endpoints = nextList
                                preferredEndpointId = ServerEndpointDraftLogic.resolvePreferredEndpointId(
                                    endpoints = nextList,
                                    mode = routeMode,
                                    currentPreferredId = preferredEndpointId,
                                )
                                notifyInputEdited()
                            }
                        },
                        onMoveEndpoint = { from, to ->
                            endpoints = ServerEndpointDraftLogic.move(endpoints, from, to)
                            notifyInputEdited()
                        },
                        onAddEndpoint = {
                            val nextId = ServerEndpointDraftLogic.nextEndpointId(endpoints)
                            endpoints = endpoints + ServerEndpointDraft(id = nextId)
                            expandedEndpointIds = expandedEndpointIds + nextId
                            showMinEnabledHint = false
                            errorVisibility.dismiss()
                        },
                        onRequestDeleteEndpoint = { idx ->
                            if (!ServerEndpointDraftLogic.canDelete(endpoints, idx)) {
                                showMinEnabledHint = true
                            } else {
                                val removedId = endpoints[idx].id
                                val remaining = endpoints.filterIndexed { i, _ -> i != idx }
                                endpoints = remaining
                                expandedEndpointIds = expandedEndpointIds - removedId
                                preferredEndpointId = ServerEndpointDraftLogic.resolvePreferredEndpointId(
                                    endpoints = remaining,
                                    mode = routeMode,
                                    currentPreferredId = preferredEndpointId,
                                )
                                showMinEnabledHint = false
                                notifyInputEdited()
                            }
                        },
                        onSelectPreferredEndpoint = { epId -> preferredEndpointId = epId },
                        onRouteModeChange = { nextMode ->
                            routeMode = nextMode
                            preferredEndpointId = ServerEndpointDraftLogic.resolvePreferredEndpointId(
                                endpoints = endpoints,
                                mode = nextMode,
                                currentPreferredId = preferredEndpointId,
                            )
                        },
                        onProbeEndpoint = { epId ->
                            focusManager.clearFocus()
                            onProbeDraftEndpoints(buildOnboardingDraft(), epId)
                        },
                        onProbeAllEndpoints = {
                            focusManager.clearFocus()
                            onProbeDraftEndpoints(buildOnboardingDraft(), null)
                        },
                        onTrustUntrustedCert = { ep, snap ->
                            onPromptEndpointTofu(buildOnboardingDraft(), ep.id, ep.effectiveLabel, snap, null)
                        },
                        onSubmit = {
                            focusManager.clearFocus()
                            errorVisibility.resetForSubmission()
                            onSubmitDraft(buildOnboardingDraft())
                        },
                    )
                }

                OnboardingStep.PLUGIN_IMPORT -> {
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

        // Shared TOFU confirmation dialog (Subsonic)
        ServerTofuConfirmDialog(
            pending = formState.pendingTofuCert,
            onConfirm = onConfirmTofuCert,
            onDismiss = onDismissTofuCert,
        )

        // Shared Plugin URL & Pre-Import Confirmation dialogs (100% Mochi)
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
                    pluginViewModel.confirmPendingImport(activateIfFirstSource = true) { installed ->
                        if (installed.isPrimarySource) {
                            toastController.showSuccess(
                                context.getString(R.string.plugin_import_success, installed.name),
                            )
                        } else {
                            lastImportedEnhancerName = installed.name
                            toastController.showInfo(
                                context.getString(
                                    R.string.server_onboarding_plugin_enhancer_hint,
                                    installed.name,
                                ),
                            )
                        }
                    }
                },
                onDismiss = pluginViewModel::dismissImportPreview,
            )
        }
    }
}

@Composable
private fun OnboardingWelcomeHubPage(
    savedServers: ImmutableList<ServerConfig>,
    installedPlugins: ImmutableList<InstalledPlugin> = persistentListOf(),
    formEnabled: Boolean,
    busy: Boolean,
    displayedError: String?,
    listState: androidx.compose.foundation.lazy.LazyListState,
    customBackupContent: (@Composable () -> Unit)?,
    backupStatusContent: (@Composable () -> Unit)?,
    onSelectSavedServer: (ServerId) -> Unit,
    onConnectServer: () -> Unit,
    onImportPlugin: () -> Unit,
    onSelectLocalFolder: () -> Unit,
    onRestoreBackup: () -> Unit,
    onOpenLicenses: () -> Unit,
) {
    val colors = AmTheme.colors
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val pluginAccent = if (colors.isDark) Color(0xFF7D7AFF) else Color(0xFF5856D6)
    val localAccent = if (colors.isDark) Color(0xFFFF9F0A) else Color(0xFFFF9500)
    val backupAccent = if (colors.isDark) Color(0xFF0A84FF) else Color(0xFF007AFF)

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .testTag("onboarding_server_screen")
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(ContinuousRoundedRectangle(19.dp))
                        .background(
                            Brush.linearGradient(
                                colors = listOf(Color(0xFFFA233B), Color(0xFFFB5C74)),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = rememberVectorPainter(WeiloMochiIcons.musicalNotes(selected = true)),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(Color.White),
                        modifier = Modifier.size(36.dp),
                    )
                }
                Text(
                    text = stringResource(R.string.welcome_to_app, stringResource(R.string.app_name)),
                    style = AmTheme.typography.title1.copy(textAlign = TextAlign.Center),
                    color = colors.labelPrimary,
                )
                Text(
                    text = stringResource(R.string.server_onboarding_subtitle),
                    style = AmTheme.typography.subhead.copy(textAlign = TextAlign.Center),
                    color = colors.labelSecondary,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }

        if (savedServers.isNotEmpty()) {
            item(key = "onboarding_saved_section") {
                val pluginSubtitleText = stringResource(R.string.server_onboarding_plugin_subtitle)
                val pluginsByServerId = remember(installedPlugins) {
                    installedPlugins.associateBy { it.serverId }
                }
                WeiloMochiListSection(
                    header = stringResource(R.string.server_onboarding_saved_header),
                    animateHeight = false,
                ) {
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
                        WeiloMochiListRow(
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
                            chevron = true,
                            enabled = formEnabled,
                            onClick = { onSelectSavedServer(server.id) },
                        )
                    }
                }
            }
        }

        item(key = "onboarding_entry_paths") {
            WeiloMochiListSection(
                header = stringResource(R.string.server_onboarding_choose_header),
                animateHeight = false,
            ) {
                WeiloMochiListRow(
                    title = stringResource(R.string.server_onboarding_connect_server_title),
                    subtitle = stringResource(R.string.server_onboarding_connect_server_subtitle),
                    leading = {
                        OnboardingIconTile(
                            spec = WeiloMochiIcons.Server,
                            tint = colors.brandPrimary,
                            selected = true,
                        )
                    },
                    chevron = true,
                    enabled = formEnabled,
                    onClick = onConnectServer,
                    modifier = Modifier.testTag("onboarding_connect_server_button"),
                )
                WeiloMochiListRow(
                    title = stringResource(R.string.server_onboarding_import_plugin_title),
                    subtitle = stringResource(R.string.server_onboarding_import_plugin_subtitle),
                    leading = {
                        OnboardingIconTile(
                            spec = WeiloMochiIcons.ExtensionPuzzle,
                            tint = pluginAccent,
                            selected = true,
                        )
                    },
                    chevron = true,
                    enabled = formEnabled,
                    onClick = onImportPlugin,
                    modifier = Modifier.testTag("onboarding_import_plugin_button"),
                )
                WeiloMochiListRow(
                    title = stringResource(R.string.server_onboarding_local_music_title),
                    subtitle = stringResource(R.string.server_onboarding_local_music_subtitle),
                    leading = {
                        OnboardingIconTile(
                            spec = WeiloMochiIcons.Folder,
                            tint = localAccent,
                            selected = true,
                        )
                    },
                    chevron = true,
                    enabled = formEnabled,
                    onClick = onSelectLocalFolder,
                    modifier = Modifier.testTag("onboarding_local_folder_button"),
                )
                if (customBackupContent == null) {
                    WeiloMochiListRow(
                        title = stringResource(R.string.server_onboarding_restore_backup_title),
                        subtitle = stringResource(R.string.server_onboarding_restore_backup_subtitle),
                        leading = {
                            OnboardingIconTile(
                                spec = WeiloMochiIcons.CloudDownload,
                                tint = backupAccent,
                                selected = true,
                            )
                        },
                        chevron = true,
                        enabled = formEnabled,
                        onClick = onRestoreBackup,
                        modifier = Modifier.testTag("onboarding_backup_import"),
                    )
                }
            }
        }

        if (customBackupContent != null) {
            item(key = "onboarding_custom_backup") {
                customBackupContent()
            }
        }

        if (busy) {
            item(key = "onboarding_hub_busy") {
                WeiloMochiTipBanner(
                    title = stringResource(R.string.server_settings_working),
                    tone = WeiloTipBannerTone.Info,
                    icon = {
                        WeiloMochiActivityIndicator(
                            size = 18.dp,
                            color = colors.brandPrimary,
                        )
                    },
                )
            }
        }

        if (displayedError != null) {
            item(key = "onboarding_hub_error") {
                ServerFormError(displayedError)
            }
        }

        if (backupStatusContent != null) {
            item(key = "onboarding_backup_status") {
                backupStatusContent()
            }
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
                    modifier = Modifier.testTag("open_licenses_button"),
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

@Composable
private fun OnboardingSubsonicServerPage(
    name: String,
    onNameChange: (String) -> Unit,
    endpoints: List<ServerEndpointDraft>,
    expandedEndpointIds: Set<String>,
    routeMode: EndpointRouteMode,
    preferredEndpointId: String?,
    endpointHealth: Map<String, EndpointHealthSnapshot>,
    isProbingEndpoints: Boolean,
    showMinEnabledHint: Boolean,
    username: String,
    onUsernameChange: (String) -> Unit,
    authMode: AuthMode,
    onAuthModeChange: (AuthMode) -> Unit,
    secret: String,
    onSecretChange: (String) -> Unit,
    busy: Boolean,
    formEnabled: Boolean,
    displayedError: String?,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onBack: () -> Unit,
    onAnyInputEdited: () -> Unit,
    onToggleExpanded: (String) -> Unit,
    onUpdateEndpoint: (Int, ServerEndpointDraft) -> Unit,
    onToggleEndpointEnabled: (Int, Boolean) -> Unit,
    onMoveEndpoint: (Int, Int) -> Unit,
    onAddEndpoint: () -> Unit,
    onRequestDeleteEndpoint: (Int) -> Unit,
    onSelectPreferredEndpoint: (String) -> Unit,
    onRouteModeChange: (EndpointRouteMode) -> Unit,
    onProbeEndpoint: (String) -> Unit,
    onProbeAllEndpoints: () -> Unit,
    onTrustUntrustedCert: (ServerEndpointDraft, EndpointHealthSnapshot) -> Unit,
    onSubmit: () -> Unit,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val topBarBackdrop = rememberLiquidBackdrop()
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topClearance = computeSettingsSubPageTopClearance(statusBarTop)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgGroupedPrimary)
            .testTag("onboarding_server_form_page"),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = topBarBackdrop,
                    enabled = true,
                    freezeRecording = { isNavTransitioning },
                )
                .imePadding()
                .testTag("onboarding_server_screen"),
            contentPadding = PaddingValues(
                start = SettingsSubPageMetrics.HorizontalPadding,
                end = SettingsSubPageMetrics.HorizontalPadding,
                top = topClearance,
                bottom = navBottom + SettingsSubPageMetrics.BottomClearanceExtra,
            ),
            verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
        ) {
            item(key = "add_server_form") {
                Column(verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing)) {
                    ServerIdentityFormCard(
                        name = name,
                        onNameChange = onNameChange,
                        enabled = formEnabled,
                        onAnyInputEdited = onAnyInputEdited,
                    )
                    ServerEndpointsEditorSection(
                        endpoints = endpoints,
                        expandedEndpointIds = expandedEndpointIds,
                        routeMode = routeMode,
                        preferredEndpointId = preferredEndpointId,
                        activeEndpointId = null,
                        endpointHealth = endpointHealth,
                        enabled = formEnabled,
                        isProbing = isProbingEndpoints,
                        showMinEnabledHint = showMinEnabledHint,
                        showRouteModePicker = true,
                        onToggleExpanded = onToggleExpanded,
                        onUpdateEndpoint = onUpdateEndpoint,
                        onToggleEndpointEnabled = onToggleEndpointEnabled,
                        onMoveEndpoint = onMoveEndpoint,
                        onAddEndpoint = onAddEndpoint,
                        onRequestDeleteEndpoint = onRequestDeleteEndpoint,
                        onSelectPreferredEndpoint = onSelectPreferredEndpoint,
                        onRouteModeChange = onRouteModeChange,
                        onProbeEndpoint = onProbeEndpoint,
                        onProbeAllEndpoints = onProbeAllEndpoints,
                        onTrustUntrustedCert = onTrustUntrustedCert,
                    )
                    ServerAccountFormCard(
                        username = username,
                        onUsernameChange = onUsernameChange,
                        authMode = authMode,
                        onAuthModeChange = onAuthModeChange,
                        secret = secret,
                        onSecretChange = onSecretChange,
                        enabled = formEnabled,
                        onAnyInputEdited = onAnyInputEdited,
                    )
                }
            }

            item(key = "add_server_actions") {
                ServerFormCard {
                    displayedError?.let { message ->
                        ServerFormError(message)
                    }

                    WeiloMochiButton(
                        onClick = onSubmit,
                        enabled = formEnabled,
                        loading = busy,
                        style = MochiButtonStyle.Filled,
                        yieldToScroll = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(ServerFormContract.TAG_SAVE_BUTTON),
                    ) {
                        Text(
                            text = stringResource(
                                if (busy) R.string.server_settings_working else R.string.server_onboarding_connect_submit,
                            ),
                            style = if (busy) AmTheme.typography.subhead else AmTheme.typography.headline,
                            color = if (formEnabled && !busy) {
                                colors.onBrandPrimary
                            } else {
                                colors.onBrandPrimary.copy(alpha = 0.72f)
                            },
                        )
                    }
                }
            }
        }

        SettingsSubPageFloatingHeader(
            title = stringResource(R.string.server_onboarding_connect_server_title),
            onBack = onBack,
            backTestTag = "onboarding_server_back_button",
            backContentDescription = stringResource(R.string.server_settings_back),
            backEnabled = !busy,
            topBarBackdrop = topBarBackdrop,
        )
    }
}

@Composable
private fun OnboardingPluginImportPage(
    pluginRuntimeAvailable: Boolean,
    importState: PluginImportUiState,
    lastImportedEnhancerName: String?,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onBack: () -> Unit,
    onImportLocalFile: () -> Unit,
    onImportFromUrl: () -> Unit,
    onDismissError: () -> Unit,
    onDismissEnhancerNotice: () -> Unit,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val topBarBackdrop = rememberLiquidBackdrop()
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topClearance = computeSettingsSubPageTopClearance(statusBarTop)
    val pluginAccent = if (colors.isDark) Color(0xFF7D7AFF) else Color(0xFF5856D6)
    val actionsEnabled = pluginRuntimeAvailable && !importState.isLoading && !importState.isConfirmingInstall

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgGroupedPrimary)
            .testTag("onboarding_plugin_import_page"),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = topBarBackdrop,
                    enabled = true,
                    freezeRecording = { isNavTransitioning || importState.pendingPreview != null },
                ),
            contentPadding = PaddingValues(
                start = SettingsSubPageMetrics.HorizontalPadding,
                end = SettingsSubPageMetrics.HorizontalPadding,
                top = topClearance,
                bottom = navBottom + SettingsSubPageMetrics.BottomClearanceExtra,
            ),
            verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
        ) {
            item(key = "onboarding_plugin_methods") {
                WeiloMochiListSection(
                    header = stringResource(R.string.server_onboarding_plugin_page_header),
                    animateHeight = false,
                ) {
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_add_from_file),
                        subtitle = stringResource(R.string.server_onboarding_plugin_file_subtitle),
                        leading = {
                            OnboardingIconTile(
                                spec = WeiloMochiIcons.DocumentText,
                                tint = colors.brandPrimary,
                                selected = true,
                            )
                        },
                        chevron = true,
                        enabled = actionsEnabled,
                        onClick = onImportLocalFile,
                        modifier = Modifier.testTag("onboarding_plugin_file_button"),
                    )
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_add_from_url),
                        subtitle = stringResource(R.string.server_onboarding_plugin_url_subtitle),
                        leading = {
                            OnboardingIconTile(
                                spec = WeiloMochiIcons.Link,
                                tint = pluginAccent,
                                selected = false,
                            )
                        },
                        chevron = true,
                        enabled = actionsEnabled,
                        onClick = onImportFromUrl,
                        modifier = Modifier.testTag("onboarding_plugin_url_button"),
                    )
                }
            }

            if (!pluginRuntimeAvailable) {
                item(key = "onboarding_plugin_unavailable") {
                    WeiloMochiTipBanner(
                        title = stringResource(R.string.server_onboarding_plugin_runtime_unavailable),
                        tone = WeiloTipBannerTone.Warning,
                    )
                }
            }

            if (importState.isLoading) {
                item(key = "onboarding_plugin_parsing") {
                    WeiloMochiTipBanner(
                        title = stringResource(R.string.plugin_import_parsing),
                        tone = WeiloTipBannerTone.Info,
                        icon = {
                            WeiloMochiActivityIndicator(
                                size = 18.dp,
                                color = colors.brandPrimary,
                            )
                        },
                    )
                }
            }

            if (!importState.errorMessage.isNullOrBlank()) {
                item(key = "onboarding_plugin_error") {
                    WeiloMochiTipBanner(
                        title = importState.errorMessage,
                        tone = WeiloTipBannerTone.Error,
                        onDismiss = onDismissError,
                    )
                }
            }

            if (!lastImportedEnhancerName.isNullOrBlank()) {
                item(key = "onboarding_plugin_enhancer_notice") {
                    WeiloMochiTipBanner(
                        title = stringResource(
                            R.string.server_onboarding_plugin_enhancer_hint,
                            lastImportedEnhancerName,
                        ),
                        tone = WeiloTipBannerTone.Success,
                        onDismiss = onDismissEnhancerNotice,
                    )
                }
            }

            item(key = "onboarding_plugin_disclaimer") {
                WeiloMochiTipBanner(
                    title = stringResource(R.string.plugin_import_disclaimer),
                    tone = WeiloTipBannerTone.Info,
                    modifier = Modifier.testTag("onboarding_plugin_disclaimer_banner"),
                )
            }
        }

        SettingsSubPageFloatingHeader(
            title = stringResource(R.string.server_onboarding_import_plugin_title),
            onBack = onBack,
            backTestTag = "onboarding_plugin_back_button",
            backContentDescription = stringResource(R.string.server_settings_back),
            backEnabled = !importState.isLoading && !importState.isConfirmingInstall,
            topBarBackdrop = topBarBackdrop,
        )
    }
}

@Composable
private fun OnboardingIconTile(
    spec: WeiloMochiIconSpec,
    tint: Color,
    selected: Boolean,
) {
    val tileShape = remember { MochiRoundedRectangle(8.dp) }
    val bgAlpha = if (AmTheme.colors.isDark) 0.18f else 0.12f
    Box(
        modifier = Modifier
            .size(32.dp)
            .background(tint.copy(alpha = bgAlpha), tileShape),
        contentAlignment = Alignment.Center,
    ) {
        WeiloMochiIcon(
            spec = spec,
            selected = selected,
            tint = tint,
            size = 18.dp,
        )
    }
}
