package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.LocalServersAutomationController
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.local.ConfirmedLocalFolderRemoval
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.plugin.PLUGIN_SCRIPT_MIME_TYPES
import com.amplayer.navidrome.ui.plugin.PluginImportUiState
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.server.AddPluginInstanceDialog
import com.amplayer.navidrome.ui.server.AddSourceChooserOverlay
import com.amplayer.navidrome.ui.server.LocalSourceDetailScreen
import com.amplayer.navidrome.ui.server.QuickRoutePickerOverlay
import com.amplayer.navidrome.ui.server.ServerManagementOverviewPane
import com.amplayer.navidrome.ui.server.ServerPluginDetailRouteHost
import com.amplayer.navidrome.ui.server.ServerPluginManagementDialogs
import com.amplayer.navidrome.ui.server.ServerSharesSheet
import com.amplayer.navidrome.ui.server.buildDefaultMusicFolderInitialUri
import com.amplayer.navidrome.ui.server.displayName
import com.amplayer.navidrome.ui.settings.computeSettingsSubPageTopClearance
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.rememberMochiAnchoredMenuController

@Immutable
data class PendingTofuCertificate(
    val draft: ServerDraft,
    val sha256Fingerprint: String,
    val subject: String,
    val issuer: String,
    val testOnly: Boolean = false,
    val musicFolder: ServerMusicFolderSelection? = null,
    val activateImmediately: Boolean = true,
    val endpointId: String? = null,
    val endpointLabel: String? = null,
    val savedServerId: ServerId? = null,
)

data class ServerMusicFolderSelection(val id: String?)

@Immutable
data class ServerFormUiState(
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
    val pendingTofuCert: PendingTofuCertificate? = null,
    val musicFolders: ImmutableList<MusicFolder>? = null,
    val connectionTestPassed: Boolean = false,
    val acceptedTestPin: String? = null,
    val acceptedTestPinEndpointId: String? = null,
    val isProbingEndpoints: Boolean = false,
    val draftEndpointHealth: Map<String, EndpointHealthSnapshot> = emptyMap(),
)

@Immutable
internal sealed interface ServerManagementSubPage {
    val routeKey: String

    data object Overview : ServerManagementSubPage {
        override val routeKey: String = "overview"
    }

    data object AddRemoteServer : ServerManagementSubPage {
        override val routeKey: String = "add_remote"
    }

    data class EditRemoteServer(val serverId: String) : ServerManagementSubPage {
        override val routeKey: String = "edit_remote:$serverId"
    }

    data class LocalSourceDetail(val serverId: String) : ServerManagementSubPage {
        override val routeKey: String = "local_detail:$serverId"
    }

    data class PluginDetail(val pluginId: String) : ServerManagementSubPage {
        override val routeKey: String = "plugin_detail:$pluginId"
    }
}

internal fun resolveServerManagementSubPage(
    showAddServer: Boolean,
    editServerId: String?,
    editPluginId: String?,
    servers: List<ServerConfig>,
    installedPlugins: List<InstalledPlugin>,
    hasPluginManager: Boolean,
): ServerManagementSubPage {
    val editingServer = editServerId?.let { id -> servers.firstOrNull { it.id.value == id } }
    val resolvedPluginId = editPluginId ?: editingServer?.takeIf { it.isPlugin }?.id?.pluginIdOrNull
    if (hasPluginManager && resolvedPluginId != null && installedPlugins.any { it.pluginId == resolvedPluginId }) {
        return ServerManagementSubPage.PluginDetail(resolvedPluginId)
    }
    if (editingServer != null && editingServer.isSubsonic) {
        return ServerManagementSubPage.EditRemoteServer(editingServer.id.value)
    }
    if (showAddServer) {
        return ServerManagementSubPage.AddRemoteServer
    }
    if (editingServer != null && editingServer.isLocalFolder) {
        return ServerManagementSubPage.LocalSourceDetail(editingServer.id.value)
    }
    return ServerManagementSubPage.Overview
}

internal fun resolveServerManagementNavForward(
    from: ServerManagementSubPage,
    to: ServerManagementSubPage,
): Boolean = when {
    from is ServerManagementSubPage.Overview && to !is ServerManagementSubPage.Overview -> true
    from !is ServerManagementSubPage.Overview && to is ServerManagementSubPage.Overview -> false
    else -> true
}

private class ServerSubPageDirectionTracker(
    private var lastPage: ServerManagementSubPage,
) {
    private var isForward: Boolean = true

    fun update(nextPage: ServerManagementSubPage): Boolean {
        if (nextPage != lastPage) {
            isForward = resolveServerManagementNavForward(lastPage, nextPage)
            lastPage = nextPage
        }
        return isForward
    }
}

@Composable
fun ServerManagementScreen(
    servers: ImmutableList<ServerConfig>,
    activeServerId: ServerId?,
    formState: ServerFormUiState,
    onBack: () -> Unit,
    onSubmitDraft: (
        draft: ServerDraft,
        musicFolder: ServerMusicFolderSelection?,
        activateImmediately: Boolean,
        onDone: () -> Unit,
    ) -> Unit,
    onConfirmTofuCert: (onDone: () -> Unit) -> Unit,
    onDismissTofuCert: () -> Unit,
    onSelectServer: (ServerId) -> Unit,
    onDeleteServer: (ServerId) -> Unit,
    onSelectLocalFolder: (folderUri: String, existingId: ServerId?) -> Unit = { _, _ -> },
    onAppendLocalFolder: (folderUri: String, targetId: ServerId) -> Unit = { _, _ -> },
    onRescanLocalFolder: (ServerConfig, com.amplayer.navidrome.local.LocalScanMode) -> Unit = { _, _ -> },
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
    onTestDraft: (ServerDraft) -> Unit = {},
    onClearForm: () -> Unit = {},
    onFormInputChanged: (() -> Unit)? = null,
    onLoadMusicFolders: (ServerId) -> Unit = {},
    routeRuntimeStates: Map<ServerId, ServerRouteRuntimeState> = emptyMap(),
    probingServerIds: Set<ServerId> = emptySet(),
    onUpdateRouteSelection: (ServerId, EndpointRouteMode, String?) -> Unit = { _, _, _ -> },
    onProbeServerEndpoints: (ServerId, String?) -> Unit = { _, _ -> },
    onProbeDraftEndpoints: (ServerDraft, String?) -> Unit = { _, _ -> },
    onPromptEndpointTofu: (ServerDraft, String, String, EndpointHealthSnapshot, ServerId?) -> Unit = { _, _, _, _, _ -> },
    onRequestServerRemoval: ((ServerId) -> Unit)? = null,
    localFoldersProvider: @Composable (ServerId) -> ImmutableList<LocalFolderStats> = { persistentListOf() },
    isLocalScanning: Boolean = false,
    onToggleLocalFolderEnabled: (ServerId, String, Boolean) -> Unit = { _, _, _ -> },
    onRemoveLocalFolder: (ServerId, String) -> Unit = { _, _ -> },
    confirmedLocalFolderRemoval: ConfirmedLocalFolderRemoval? = null,
    onImportBackup: (() -> Unit)? = null,
    backupStatusContent: (@Composable () -> Unit)? = null,
    onSetBackgroundCatalogSyncEnabled: (ServerId, Boolean) -> Unit = { _, _ -> },
    pluginViewModel: PluginSourceViewModel? = null,
    onPluginAuthChanged: (ServerId) -> Unit = {},
) {
    var showAddServer by rememberSaveable { mutableStateOf(false) }
    var showAddSourceMenu by rememberSaveable { mutableStateOf(false) }
    var showPluginUrlDialog by rememberSaveable { mutableStateOf(false) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var editPluginId by rememberSaveable { mutableStateOf<String?>(null) }
    var openPluginVariablesForId by rememberSaveable { mutableStateOf<String?>(null) }
    var quickAuthPluginId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCreateInstancePkg by remember { mutableStateOf<InstalledPluginPackage?>(null) }
    var isCreatingInstance by remember { mutableStateOf(false) }
    var createInstanceError by remember { mutableStateOf<String?>(null) }
    var routePickerServerId by rememberSaveable { mutableStateOf<String?>(null) }
    var sharesServerId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var resetId by rememberSaveable { mutableStateOf<String?>(null) }

    val installedPlugins = pluginViewModel?.installedPlugins?.collectAsStateWithLifecycle()?.value
        ?: persistentListOf()
    val multiInstancePackages = pluginViewModel?.multiInstancePackages?.collectAsStateWithLifecycle()?.value
        ?: persistentListOf()
    val enhancerPlugins = pluginViewModel?.enhancerPlugins?.collectAsStateWithLifecycle()?.value
        ?: persistentListOf()
    val pluginImportState = pluginViewModel?.importState?.collectAsStateWithLifecycle()?.value
        ?: PluginImportUiState()
    val updatingPluginIds = pluginViewModel?.updatingPluginIds?.collectAsStateWithLifecycle()?.value
        ?: emptySet()
    val isCheckingPluginUpdates = pluginViewModel?.isCheckingUpdates?.collectAsStateWithLifecycle()?.value
        ?: false
    val hasUrlInstalledPlugins = remember(installedPlugins) {
        installedPlugins.any { !it.srcUrl.isNullOrBlank() }
    }
    LaunchedEffect(pluginViewModel) {
        pluginViewModel?.checkPluginUpdates(force = false)
    }
    val pluginsByServerId = remember(installedPlugins) {
        installedPlugins.associateBy { it.serverId }
    }
    val editing = servers.firstOrNull { it.id.value == editId }
    val quickAuthPlugin = quickAuthPluginId?.let { id ->
        installedPlugins.firstOrNull { it.pluginId == id }
    }
    val routePickerServer = servers.firstOrNull { it.id.value == routePickerServerId && !it.isLocalFolder }
    val sharesServer = servers.firstOrNull { srv ->
        srv.id.value == sharesServerId &&
            pluginsByServerId[srv.id]?.capabilities?.supportsShareManagement == true
    }
    val deleting = servers.firstOrNull { it.id.value == deleteId }
    val resetting = servers.firstOrNull { it.id.value == resetId && it.isLocalFolder }
    val remoteEditId = editing?.takeIf { it.isSubsonic }?.id

    // Pop back cleanly if the currently viewed server or plugin was removed externally.
    LaunchedEffect(editId, servers) { if (editId != null && servers.none { it.id.value == editId }) editId = null }
    LaunchedEffect(editPluginId, installedPlugins) {
        if (editPluginId != null && installedPlugins.none { it.pluginId == editPluginId }) editPluginId = null
    }
    LaunchedEffect(pluginImportState.pendingPreview) { if (pluginImportState.pendingPreview != null) showPluginUrlDialog = false }
    LaunchedEffect(remoteEditId) { remoteEditId?.let(onLoadMusicFolders) }

    val goBack: () -> Unit = {
        if (!formState.isSubmitting) {
            onClearForm()
            when {
                showAddSourceMenu -> showAddSourceMenu = false
                sharesServerId != null -> sharesServerId = null
                routePickerServerId != null -> routePickerServerId = null
                showAddServer || editId != null || editPluginId != null -> {
                    showAddServer = false
                    editId = null
                    editPluginId = null
                }
                else -> onBack()
            }
        }
    }
    val activeSubPage = resolveServerManagementSubPage(
        showAddServer, editId, editPluginId, servers, installedPlugins, pluginViewModel != null,
    )
    val serversAutomation = LocalServersAutomationController.current
    LaunchedEffect(serversAutomation, activeSubPage, serversAutomation?.pendingPluginDetailId) {
        if (activeSubPage !is ServerManagementSubPage.Overview && quickAuthPluginId != null) quickAuthPluginId = null
        val ctrl = serversAutomation ?: return@LaunchedEffect
        val pending = ctrl.pendingPluginDetailId
        if (pending != null && installedPlugins.any { it.pluginId == pending }) editPluginId = pending
        ctrl.syncSubPage(activeSubPage.routeKey, (activeSubPage as? ServerManagementSubPage.PluginDetail)?.pluginId)
    }
    LaunchedEffect(serversAutomation?.dismissSubPageEpoch) { if ((serversAutomation?.dismissSubPageEpoch ?: 0) > 0) { showAddServer = false; editId = null; editPluginId = null; quickAuthPluginId = null } }
    val directionTracker = remember { ServerSubPageDirectionTracker(activeSubPage) }
    val subPageIsForward = directionTracker.update(activeSubPage)

    // Snapshot caches keep outgoing sub-pages rendered cleanly during pop animations even if
    // the server or plugin was just removed/uninstalled, updated outside composition via LaunchedEffect.
    val cachedServers = remember {
        mutableMapOf<String, ServerConfig>().apply {
            servers.forEach { put(it.id.value, it) }
        }
    }
    LaunchedEffect(servers) {
        servers.forEach { cachedServers[it.id.value] = it }
    }
    val cachedPlugins = remember {
        mutableMapOf<String, InstalledPlugin>().apply {
            installedPlugins.forEach { put(it.pluginId, it) }
        }
    }
    LaunchedEffect(installedPlugins) {
        installedPlugins.forEach { cachedPlugins[it.pluginId] = it }
    }

    BackHandler(
        enabled = deleting == null && resetting == null && !showAddSourceMenu && routePickerServer == null &&
            sharesServer == null && !showPluginUrlDialog && pluginImportState.pendingPreview == null &&
            quickAuthPlugin == null && activeSubPage !is ServerManagementSubPage.PluginDetail,
        onBack = goBack,
    )

    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val pluginFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pluginViewModel?.previewLocalScriptUri(uri)
        }
    }
    var pickerTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var appendFolder by rememberSaveable { mutableStateOf(false) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val target = pickerTarget?.let(::ServerId)
        val append = appendFolder
        pickerTarget = null
        appendFolder = false
        if (uri != null && (target == null || servers.any { it.id == target && it.isLocalFolder })) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            if (append && target != null) {
                onAppendLocalFolder(uri.toString(), target)
            } else {
                onSelectLocalFolder(uri.toString(), target)
            }
        }
    }
    fun pickFolder(target: ServerId? = null, append: Boolean = false) {
        pickerTarget = target?.value
        appendFolder = append
        folderPicker.launch(buildDefaultMusicFolderInitialUri())
    }

    val colors = AmTheme.colors
    val backdrop = rememberLiquidBackdrop()
    val overviewTopBarBackdrop = rememberLiquidBackdrop()
    val serverBackdropTracker = rememberModalBackdropDemandTracker()
    val addSourceController = rememberMochiAnchoredMenuController()
    val routePickerController = rememberMochiAnchoredMenuController()
    var addSourceAnchorBounds by remember { mutableStateOf<Rect?>(null) }
    var routePickerAnchorBounds by remember { mutableStateOf<Rect?>(null) }
    val hasOverlay = deleting != null ||
        resetting != null ||
        showAddSourceMenu ||
        addSourceController.isOverlayMounted ||
        routePickerServer != null ||
        routePickerController.isOverlayMounted ||
        sharesServer != null ||
        showPluginUrlDialog ||
        pluginImportState.pendingPreview != null ||
        quickAuthPlugin != null ||
        pendingCreateInstancePkg != null ||
        serverBackdropTracker.isActive
    val isCollapsingAnchoredMenu = deleting == null &&
        resetting == null &&
        !showAddSourceMenu &&
        routePickerServer == null &&
        sharesServer == null &&
        (addSourceController.isOverlayMounted || routePickerController.isOverlayMounted)

    val localSourceLabel = stringResource(R.string.server_management_source_local)
    val pluginSourceLabel = stringResource(R.string.server_management_source_plugin)
    val selectServerWithToast: (ServerConfig) -> Unit = { targetServer ->
        onSelectServer(targetServer.id)
        val routeLabel = when {
            targetServer.isLocalFolder -> localSourceLabel
            targetServer.isPlugin -> pluginSourceLabel
            else -> {
                val runtime = routeRuntimeStates[targetServer.id]
                val activeEpId = runtime?.activeEndpointId
                    ?: runtime?.lastSucceededEndpointId
                    ?: targetServer.preferredEndpointId
                targetServer.resolvedEndpoints().firstOrNull { it.id == activeEpId }?.effectiveLabel
                    ?: targetServer.resolvedEndpoints().firstOrNull()?.effectiveLabel
            }
        }
        toastController.showServerSwitch(
            serverName = targetServer.displayName(context.resources),
            routeLabel = routeLabel,
        )
    }

    val activeServer = servers.firstOrNull { it.id == activeServerId }
    val otherServers = remember(servers, activeServerId) {
        servers.filterNot { it.id == activeServerId }
    }
    val closeSubPage: () -> Unit = {
        showAddServer = false
        editId = null
        editPluginId = null
    }
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val overviewTopClearance = computeSettingsSubPageTopClearance(statusBarTop)

    CompositionLocalProvider(
        LocalLiquidBackdrop provides backdrop,
        LocalModalBackdropDemandTracker provides serverBackdropTracker,
    ) {
        ProvideWeiloMochiBackdrop(backdrop) {
            ServerConfirmationHost(
                modifier = modifier.fillMaxSize(),
                confirmation = when {
                    deleting != null -> ServerConfirmation.deleteLibrary(deleting.name)
                    resetting != null -> ServerConfirmation(
                        R.string.server_settings_local_reset,
                        R.string.server_settings_reset_body,
                        resetting.name,
                        R.string.server_settings_local_reset,
                    )
                    else -> null
                },
                backdrop = backdrop,
                isSubmitting = formState.isSubmitting,
                onDismiss = { deleteId = null; resetId = null },
                onConfirm = {
                    if (formState.isSubmitting) return@ServerConfirmationHost
                    val targetDeleting = deleting
                    val targetResetting = resetting
                    deleteId = null
                    resetId = null
                    if (targetDeleting != null) {
                        if (editId == targetDeleting.id.value) editId = null
                        onDeleteServer(targetDeleting.id)
                    } else if (targetResetting != null) {
                        pickFolder(targetResetting.id)
                    }
                },
            ) { confirmationVisible ->
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .liquidGlassSource(
                                backdrop = backdrop,
                                enabled = confirmationVisible || hasOverlay,
                                freezeRecording = { !confirmationVisible && isCollapsingAnchoredMenu },
                            ),
                    ) {
                        IosParallaxNavHost(
                            targetState = activeSubPage,
                            isRootSwitch = false,
                            isForward = subPageIsForward,
                            contentKey = { it.routeKey },
                            containerColor = colors.bgGroupedPrimary,
                            modifier = Modifier.fillMaxSize(),
                        ) { subPage ->
                            when (subPage) {
                                is ServerManagementSubPage.PluginDetail -> {
                                    val targetPlugin = installedPlugins.firstOrNull { it.pluginId == subPage.pluginId }
                                        ?: cachedPlugins[subPage.pluginId]
                                    if (targetPlugin != null && pluginViewModel != null) {
                                        ServerPluginDetailRouteHost(
                                            targetPlugin = targetPlugin,
                                            pluginViewModel = pluginViewModel,
                                            activeServerId = activeServerId,
                                            enhancerPlugins = enhancerPlugins,
                                            updatingPluginIds = updatingPluginIds,
                                            openVariablesInitially = openPluginVariablesForId == targetPlugin.pluginId,
                                            onConsumedOpenVariables = { openPluginVariablesForId = null },
                                            onCloseSubPage = closeSubPage,
                                            onSelectServer = onSelectServer,
                                            onPluginAuthChanged = onPluginAuthChanged,
                                        )
                                    }
                                }

                                ServerManagementSubPage.AddRemoteServer,
                                is ServerManagementSubPage.EditRemoteServer,
                                -> {
                                    val targetServer = (subPage as? ServerManagementSubPage.EditRemoteServer)?.let { edit ->
                                        servers.firstOrNull { it.id.value == edit.serverId }
                                            ?: cachedServers[edit.serverId]
                                    }
                                    key(targetServer?.id?.value) {
                                        AddServerScreen(
                                            formState = formState,
                                            onBack = goBack,
                                            modifier = Modifier.fillMaxSize(),
                                            server = targetServer,
                                            onDelete = {
                                                targetServer?.let { onDeleteServer(it.id) }
                                                editId = null
                                            },
                                            onRequestServerRemoval = onRequestServerRemoval,
                                            onAddLocalFolder = { pickFolder() },
                                            onImportPluginFile = { pluginFilePicker.launch(PLUGIN_SCRIPT_MIME_TYPES) },
                                            onImportPluginUrl = {
                                                pluginViewModel?.clearImportError()
                                                showPluginUrlDialog = true
                                            },
                                            multiInstancePackages = multiInstancePackages,
                                            onAddPluginInstance = { pkg ->
                                                createInstanceError = null
                                                pendingCreateInstancePkg = pkg
                                            },
                                        )
                                    }
                                }

                                is ServerManagementSubPage.LocalSourceDetail -> {
                                    val targetLocal = servers.firstOrNull { it.id.value == subPage.serverId }
                                        ?: cachedServers[subPage.serverId]
                                    if (targetLocal != null) {
                                        val localFolders = localFoldersProvider(targetLocal.id)
                                        LocalSourceDetailScreen(
                                            server = targetLocal,
                                            isActive = targetLocal.id == activeServerId,
                                            folders = localFolders,
                                            isScanning = isLocalScanning && targetLocal.id == activeServerId,
                                            isSubmitting = formState.isSubmitting,
                                            errorMessage = formState.errorMessage,
                                            confirmedLocalFolderRemoval = confirmedLocalFolderRemoval,
                                            onBack = goBack,
                                            onSelectAsActive = { selectServerWithToast(targetLocal) },
                                            onAddFolder = { folderUri -> onAppendLocalFolder(folderUri, targetLocal.id) },
                                            onToggleFolderEnabled = { folderUri, next ->
                                                onToggleLocalFolderEnabled(targetLocal.id, folderUri, next)
                                            },
                                            onRemoveFolder = { folderUri -> onRemoveLocalFolder(targetLocal.id, folderUri) },
                                            onRescan = { mode -> onRescanLocalFolder(targetLocal, mode) },
                                            onRequestResetAllFolders = { resetId = targetLocal.id.value },
                                            onRequestRemoveSource = {
                                                if (onRequestServerRemoval != null) {
                                                    onRequestServerRemoval(targetLocal.id)
                                                } else {
                                                    deleteId = targetLocal.id.value
                                                }
                                            },
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                }

                                ServerManagementSubPage.Overview -> {
                                    ServerManagementOverviewPane(
                                        servers = servers,
                                        activeServer = activeServer,
                                        otherServers = otherServers,
                                        pluginsByServerId = pluginsByServerId,
                                        routeRuntimeStates = routeRuntimeStates,
                                        isSubmitting = formState.isSubmitting,
                                        errorMessage = formState.errorMessage,
                                        listState = listState,
                                        overviewTopClearance = overviewTopClearance,
                                        navBottom = navBottom,
                                        overviewTopBarBackdrop = overviewTopBarBackdrop,
                                        confirmationVisible = confirmationVisible,
                                        hasOverlay = hasOverlay,
                                        addSourceController = addSourceController,
                                        routePickerController = routePickerController,
                                        routePickerServerId = routePickerServerId,
                                        backupStatusContent = backupStatusContent,
                                        pluginViewModel = pluginViewModel,
                                        installedPlugins = installedPlugins,
                                        pluginImportState = pluginImportState,
                                        isCheckingPluginUpdates = isCheckingPluginUpdates,
                                        hasUrlInstalledPlugins = hasUrlInstalledPlugins,
                                        onBack = goBack,
                                        onAddSourceAnchorChanged = { addSourceAnchorBounds = it },
                                        onOpenAddSourceMenu = { anchor ->
                                            addSourceAnchorBounds = anchor
                                            showAddSourceMenu = true
                                        },
                                        onOpenServerDetail = { server, pluginMeta ->
                                            onClearForm()
                                            if (server.isPlugin && pluginMeta != null) {
                                                editPluginId = pluginMeta.pluginId
                                            } else {
                                                editId = server.id.value
                                            }
                                        },
                                        onSelectOtherServer = selectServerWithToast,
                                        onQuickRouteBoundsChanged = { routePickerAnchorBounds = it },
                                        onOpenQuickRoutePicker = { serverIdValue, anchor ->
                                            routePickerAnchorBounds = anchor
                                            routePickerServerId = serverIdValue
                                        },
                                        onOpenQuickPluginAuth = { pluginId -> quickAuthPluginId = pluginId },
                                        onOpenServerShares = { server -> sharesServerId = server.id.value },
                                        onLaunchPluginFilePicker = { pluginFilePicker.launch(PLUGIN_SCRIPT_MIME_TYPES) },
                                        onOpenPluginUrlDialog = { showPluginUrlDialog = true },
                                        onOpenPluginDetail = { pluginId -> editPluginId = pluginId },
                                    )
                                }
                            }
                        }
                    }

                    AddSourceChooserOverlay(
                        visible = showAddSourceMenu,
                        showPluginImport = pluginViewModel != null,
                        showBackupImport = onImportBackup != null,
                        backdrop = backdrop,
                        anchorBoundsInWindow = addSourceAnchorBounds,
                        controller = addSourceController,
                        onAddLocal = {
                            showAddSourceMenu = false
                            pickFolder()
                        },
                        onAddPluginFile = {
                            showAddSourceMenu = false
                            pluginFilePicker.launch(PLUGIN_SCRIPT_MIME_TYPES)
                        },
                        onAddPluginUrl = {
                            showAddSourceMenu = false
                            pluginViewModel?.clearImportError()
                            showPluginUrlDialog = true
                        },
                        onImportBackup = {
                            showAddSourceMenu = false
                            onImportBackup?.invoke()
                        },
                        onDismiss = { showAddSourceMenu = false },
                        multiInstancePackages = multiInstancePackages,
                        onAddPluginInstance = { pkg ->
                            showAddSourceMenu = false
                            createInstanceError = null
                            pendingCreateInstancePkg = pkg
                        },
                    )

                    if (pluginViewModel != null) {
                        ServerPluginManagementDialogs(
                            pluginViewModel = pluginViewModel,
                            pluginImportState = pluginImportState,
                            showPluginUrlDialog = showPluginUrlDialog,
                            quickAuthPlugin = quickAuthPlugin,
                            onDismissUrlDialog = { showPluginUrlDialog = false },
                            onDismissQuickAuth = { quickAuthPluginId = null },
                            onPluginAuthChanged = onPluginAuthChanged,
                            onMultiInstancePackageInstalled = { pkg -> createInstanceError = null; pendingCreateInstancePkg = pkg },
                            onPluginRequiresSetup = { plugin, _ -> openPluginVariablesForId = plugin.pluginId; editPluginId = plugin.pluginId },
                        )
                        AddPluginInstanceDialog(
                            pkg = pendingCreateInstancePkg,
                            isCreating = isCreatingInstance,
                            errorMessage = createInstanceError,
                            onCreate = { packageId, instanceName ->
                                isCreatingInstance = true; createInstanceError = null
                                pluginViewModel.createPluginInstance(
                                    packageId = packageId,
                                    instanceName = instanceName,
                                    activateIfFirstSource = false,
                                    onCreated = { created ->
                                        isCreatingInstance = false; pendingCreateInstancePkg = null
                                        toastController.showSuccess(context.getString(R.string.plugin_multi_instance_created_toast, created.name))
                                        openPluginVariablesForId = created.pluginId; editPluginId = created.pluginId
                                    },
                                    onError = { err -> isCreatingInstance = false; createInstanceError = err },
                                )
                            },
                            onDismiss = { pendingCreateInstancePkg = null; createInstanceError = null },
                        )
                    }

                    QuickRoutePickerOverlay(
                        server = routePickerServer,
                        runtimeState = routePickerServer?.let { routeRuntimeStates[it.id] },
                        isProbing = routePickerServer?.id in probingServerIds,
                        backdrop = backdrop,
                        anchorBoundsInWindow = routePickerAnchorBounds,
                        controller = routePickerController,
                        onSelectRoute = { mode, prefId ->
                            routePickerServer?.let { srv ->
                                onUpdateRouteSelection(srv.id, mode, prefId)
                            }
                        },
                        onProbeAll = {
                            routePickerServer?.let { srv -> onProbeServerEndpoints(srv.id, null) }
                        },
                        onDismiss = { routePickerServerId = null },
                    )

                    ServerSharesSheet(
                        server = sharesServer,
                        onDismiss = { sharesServerId = null },
                    )
                }
            }
        }
    }
}
