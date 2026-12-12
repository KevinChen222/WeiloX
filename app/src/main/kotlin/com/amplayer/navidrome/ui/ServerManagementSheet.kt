package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuSurfaceTokens
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.asRawBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.backdropEpoch
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginUpdateResult
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.local.ConfirmedLocalFolderRemoval
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.plugin.PLUGIN_SCRIPT_MIME_TYPES
import com.amplayer.navidrome.ui.plugin.PluginAuthSheet
import com.amplayer.navidrome.ui.plugin.PluginDetailScreen
import com.amplayer.navidrome.ui.plugin.PluginIconBadge
import com.amplayer.navidrome.ui.plugin.PluginImportConfirmDialog
import com.amplayer.navidrome.ui.plugin.PluginImportOrigin
import com.amplayer.navidrome.ui.plugin.PluginImportUiState
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.plugin.PluginUrlImportDialog
import com.amplayer.navidrome.ui.server.LocalSourceDetailScreen
import com.amplayer.navidrome.ui.server.QuickRoutePickerOverlay
import com.amplayer.navidrome.ui.server.ServerRemovalImpact
import com.amplayer.navidrome.ui.server.formatRemoteOverviewSubtitle
import com.amplayer.navidrome.ui.server.healthToneColor
import com.amplayer.navidrome.ui.server.resolveServerHealthTone
import com.amplayer.navidrome.ui.server.routeModeLabel
import com.amplayer.navidrome.ui.settings.SettingsSubPageFloatingHeader
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.computeSettingsSubPageTopClearance
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiAlign
import ui.feice.mochi.basic.MochiAnchoredMenuController
import ui.feice.mochi.basic.MochiAnchoredMenuOverlay
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiOpenMode
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.menu.MochiReopenSuppression
import ui.feice.mochi.basic.mochiMenuTarget
import ui.feice.mochi.basic.rememberMochiAnchoredMenuController
import ui.feice.mochi.effect.glass.mochiBackdropFromRaw
import ui.feice.mochi.list.MochiListSectionHeader
import ui.feice.mochi.shape.MochiRoundedRectangle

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

private const val AddSourceTargetRemote = "add_source_remote"
private const val AddSourceTargetLocal = "add_source_local"
private const val AddSourceTargetPluginFile = "add_source_plugin_file"
private const val AddSourceTargetPluginUrl = "add_source_plugin_url"
private const val AddSourceTargetBackup = "add_source_backup"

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
    onRescanLocalFolder: (ServerConfig) -> Unit = {},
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
    var quickAuthPluginId by rememberSaveable { mutableStateOf<String?>(null) }
    var routePickerServerId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var resetId by rememberSaveable { mutableStateOf<String?>(null) }

    val installedPlugins = pluginViewModel?.installedPlugins?.collectAsStateWithLifecycle()?.value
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
    val resolvedPluginEditId = editPluginId ?: editing?.takeIf { it.isPlugin }?.id?.pluginIdOrNull
    val editingPlugin = resolvedPluginEditId?.let { id ->
        installedPlugins.firstOrNull { it.pluginId == id }
    }
    val quickAuthPlugin = quickAuthPluginId?.let { id ->
        installedPlugins.firstOrNull { it.pluginId == id }
    }
    val routePickerServer = servers.firstOrNull { it.id.value == routePickerServerId && it.isSubsonic }
    val deleting = servers.firstOrNull { it.id.value == deleteId }
    val resetting = servers.firstOrNull { it.id.value == resetId && it.isLocalFolder }
    val remoteEditId = editing?.takeIf { it.isSubsonic }?.id

    // Pop back cleanly if the currently viewed server or plugin was removed externally.
    LaunchedEffect(editId, servers) {
        if (editId != null && servers.none { it.id.value == editId }) {
            editId = null
        }
    }
    LaunchedEffect(editPluginId, installedPlugins) {
        if (editPluginId != null && installedPlugins.none { it.pluginId == editPluginId }) {
            editPluginId = null
        }
    }
    LaunchedEffect(pluginImportState.pendingPreview) {
        if (pluginImportState.pendingPreview != null) {
            showPluginUrlDialog = false
        }
    }
    LaunchedEffect(remoteEditId) {
        remoteEditId?.let(onLoadMusicFolders)
    }

    val goBack: () -> Unit = {
        if (!formState.isSubmitting) {
            onClearForm()
            when {
                showAddSourceMenu -> showAddSourceMenu = false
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
        showAddServer = showAddServer,
        editServerId = editId,
        editPluginId = editPluginId,
        servers = servers,
        installedPlugins = installedPlugins,
        hasPluginManager = pluginViewModel != null,
    )
    val directionTracker = remember { ServerSubPageDirectionTracker(activeSubPage) }
    val subPageIsForward = directionTracker.update(activeSubPage)

    // Snapshot caches keep outgoing sub-pages rendered cleanly during pop animations even if
    // the server or plugin was just removed/uninstalled.
    val cachedServers = remember { mutableMapOf<String, ServerConfig>() }
    servers.forEach { cachedServers[it.id.value] = it }
    val cachedPlugins = remember { mutableMapOf<String, InstalledPlugin>() }
    installedPlugins.forEach { cachedPlugins[it.pluginId] = it }

    BackHandler(
        enabled = deleting == null &&
            resetting == null &&
            !showAddSourceMenu &&
            routePickerServer == null &&
            !showPluginUrlDialog &&
            pluginImportState.pendingPreview == null &&
            quickAuthPlugin == null &&
            activeSubPage !is ServerManagementSubPage.PluginDetail,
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
        folderPicker.launch(null)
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
        showPluginUrlDialog ||
        pluginImportState.pendingPreview != null ||
        quickAuthPlugin != null ||
        serverBackdropTracker.isActive
    val isCollapsingAnchoredMenu = deleting == null &&
        resetting == null &&
        !showAddSourceMenu &&
        routePickerServer == null &&
        (addSourceController.isOverlayMounted || routePickerController.isOverlayMounted)

    val selectServerWithToast: (ServerConfig) -> Unit = { targetServer ->
        onSelectServer(targetServer.id)
        val routeLabel = when {
            targetServer.isLocalFolder -> "本机音乐库"
            targetServer.isPlugin -> "音源插件"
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
            serverName = targetServer.name,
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
                                val pluginUninstalledMsg = stringResource(R.string.plugin_detail_uninstalled)
                                val pluginRouteLabel = stringResource(R.string.plugin_section_header)
                                PluginDetailScreen(
                                    plugin = targetPlugin,
                                    isActive = targetPlugin.serverId == activeServerId,
                                    availableEnhancers = enhancerPlugins,
                                    isUpdating = targetPlugin.pluginId in updatingPluginIds,
                                    onBack = closeSubPage,
                                    onSelectAsActive = {
                                        onSelectServer(targetPlugin.serverId)
                                        toastController.showServerSwitch(
                                            serverName = targetPlugin.name,
                                            routeLabel = pluginRouteLabel,
                                        )
                                    },
                                    onSetEnabled = { nextEnabled ->
                                        pluginViewModel.setPluginEnabled(targetPlugin.pluginId, nextEnabled) { err ->
                                            toastController.showError(err)
                                        }
                                    },
                                    onAttachEnhancer = { enhancerId ->
                                        pluginViewModel.attachEnhancer(targetPlugin.pluginId, enhancerId) { res ->
                                            res.onFailure { err ->
                                                err.message?.takeIf { it.isNotBlank() }?.let(toastController::showError)
                                            }
                                        }
                                    },
                                    onUpdateFromUrl = {
                                        pluginViewModel.checkPluginUpdateFromUrl(targetPlugin.pluginId) { res ->
                                            res.onSuccess { outcome ->
                                                when (outcome) {
                                                    PluginUpdateResult.UpToDate -> {
                                                        toastController.showInfo(
                                                            context.getString(R.string.plugin_detail_update_up_to_date),
                                                        )
                                                    }

                                                    is PluginUpdateResult.Updated -> {
                                                        toastController.showSuccess(
                                                            context.getString(
                                                                R.string.plugin_detail_update_success,
                                                                outcome.plugin.version ?: "",
                                                            ),
                                                        )
                                                    }

                                                    is PluginUpdateResult.RequiresConfirmation -> Unit
                                                }
                                            }.onFailure { err ->
                                                toastController.showError(
                                                    err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName,
                                                )
                                            }
                                        }
                                    },
                                    onUninstall = {
                                        pluginViewModel.uninstallPlugin(
                                            pluginId = targetPlugin.pluginId,
                                            onCompleted = {
                                                closeSubPage()
                                                toastController.showInfo(pluginUninstalledMsg)
                                            },
                                            onError = toastController::showError,
                                        )
                                    },
                                    onStartQrLogin = pluginViewModel::startQrLogin,
                                    onPollQrLogin = pluginViewModel::pollQrLogin,
                                    onSubmitWebAuthCookies = pluginViewModel::submitWebAuthCookies,
                                    onLoadUserVariables = pluginViewModel::getUserVariables,
                                    onSaveUserVariables = pluginViewModel::saveUserVariables,
                                    onRefreshAuthStatus = pluginViewModel::refreshAuthStatus,
                                    onLogout = pluginViewModel::logoutPlugin,
                                    onAuthChanged = { onPluginAuthChanged(targetPlugin.serverId) },
                                    modifier = Modifier.fillMaxSize(),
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
                                    onSubmitDraft = { draft, folder ->
                                        onSubmitDraft(draft, folder, draft.id == null, closeSubPage)
                                    },
                                    onConfirmTofuCert = {
                                        onConfirmTofuCert(closeSubPage)
                                    },
                                    onDismissTofuCert = onDismissTofuCert,
                                    modifier = Modifier.fillMaxSize(),
                                    server = targetServer,
                                    onTestDraft = onTestDraft,
                                    onInputChanged = onFormInputChanged ?: onClearForm,
                                    onDelete = {
                                        targetServer?.let { onDeleteServer(it.id) }
                                        editId = null
                                    },
                                    existingServerCount = servers.size,
                                    runtimeState = targetServer?.let { routeRuntimeStates[it.id] },
                                    isServerProbing = targetServer?.id in probingServerIds,
                                    onSubmitDraftWithActivation = { draft, folder, activateImmediately ->
                                        onSubmitDraft(draft, folder, activateImmediately, closeSubPage)
                                    },
                                    onUpdateRouteSelection = onUpdateRouteSelection,
                                    onProbeServerEndpoints = onProbeServerEndpoints,
                                    onProbeDraftEndpoints = onProbeDraftEndpoints,
                                    onPromptEndpointTofu = onPromptEndpointTofu,
                                    onRequestServerRemoval = onRequestServerRemoval,
                                    onSetBackgroundCatalogSyncEnabled = onSetBackgroundCatalogSyncEnabled,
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
                                    onRescan = { onRescanLocalFolder(targetLocal) },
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
                            val isNavTransitioning = LocalIsNavTransitioning.current
                            val isOverviewScrolled by remember(listState) {
                                derivedStateOf {
                                    listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
                                }
                            }
                            val overviewTopBarBackdropEnabled = isOverviewScrolled ||
                                isNavTransitioning ||
                                confirmationVisible ||
                                hasOverlay
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(colors.bgGroupedPrimary),
                            ) {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .liquidGlassSource(
                                            backdrop = overviewTopBarBackdrop,
                                            enabled = overviewTopBarBackdropEnabled,
                                            freezeRecording = { isNavTransitioning || confirmationVisible || hasOverlay },
                                        )
                                        .testTag("server_management_list"),
                                    contentPadding = PaddingValues(
                                        start = SettingsSubPageMetrics.HorizontalPadding,
                                        end = SettingsSubPageMetrics.HorizontalPadding,
                                        top = overviewTopClearance,
                                        bottom = navBottom + SettingsSubPageMetrics.BottomClearanceExtra,
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
                                ) {
                                    if (backupStatusContent != null) {
                                        item(key = "server_backup_status") {
                                            backupStatusContent()
                                        }
                                    }

                                    if (activeServer != null) {
                                        item(key = "active_${activeServer.id.value}") {
                                            val activePluginMeta = pluginsByServerId[activeServer.id]
                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                MochiListSectionHeader(
                                                    text = stringResource(R.string.server_settings_section_active),
                                                    color = colors.labelSecondary,
                                                )
                                                ServerOverviewCard(
                                                    server = activeServer,
                                                    runtime = routeRuntimeStates[activeServer.id],
                                                    pluginMeta = activePluginMeta,
                                                    isActive = true,
                                                    enabled = !formState.isSubmitting,
                                                    isQuickRouteTriggerHidden = routePickerController.isTriggerHidden &&
                                                        routePickerServerId == activeServer.id.value,
                                                    onQuickRouteBoundsChanged = { routePickerAnchorBounds = it },
                                                    onOpenDetail = {
                                                        onClearForm()
                                                        if (activeServer.isPlugin && activePluginMeta != null) {
                                                            editPluginId = activePluginMeta.pluginId
                                                        } else {
                                                            editId = activeServer.id.value
                                                        }
                                                    },
                                                    onSwitchServer = {},
                                                    onQuickRoutePicker = { anchor ->
                                                        if (!MochiReopenSuppression.isSuppressed(anchor)) {
                                                            routePickerAnchorBounds = anchor
                                                            routePickerServerId = activeServer.id.value
                                                        }
                                                    },
                                                    onOpenPluginAuth = activePluginMeta
                                                        ?.takeIf { it.authSpec.hasAnyAuthMethod }
                                                        ?.let { meta -> { quickAuthPluginId = meta.pluginId } },
                                                )
                                            }
                                        }
                                    }

                                    if (otherServers.isNotEmpty()) {
                                        itemsIndexed(otherServers, key = { _, it -> it.id.value }) { index, server ->
                                            val pluginMeta = pluginsByServerId[server.id]
                                            val card: @Composable () -> Unit = {
                                                ServerOverviewCard(
                                                    server = server,
                                                    runtime = routeRuntimeStates[server.id],
                                                    pluginMeta = pluginMeta,
                                                    isActive = false,
                                                    enabled = !formState.isSubmitting,
                                                    onOpenDetail = {
                                                        onClearForm()
                                                        if (server.isPlugin && pluginMeta != null) {
                                                            editPluginId = pluginMeta.pluginId
                                                        } else {
                                                            editId = server.id.value
                                                        }
                                                    },
                                                    onSwitchServer = { selectServerWithToast(server) },
                                                    onQuickRoutePicker = {},
                                                )
                                            }
                                            if (index == 0) {
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    MochiListSectionHeader(
                                                        text = stringResource(R.string.server_settings_section_others),
                                                        color = colors.labelSecondary,
                                                    )
                                                    card()
                                                }
                                            } else {
                                                card()
                                            }
                                        }
                                    }

                                    if (pluginViewModel != null) {
                                        item(key = "plugin_sources_section") {
                                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    MochiListSectionHeader(
                                                        text = stringResource(R.string.plugin_section_header),
                                                        color = colors.labelSecondary,
                                                    )
                                                    if (installedPlugins.isNotEmpty()) {
                                                        WeiloMochiButton(
                                                            onClick = {
                                                                pluginViewModel.checkPluginUpdates(force = true) { updates ->
                                                                    val availableCount = updates.count { it.hasUpdate }
                                                                    if (availableCount > 0) {
                                                                        toastController.showInfo(
                                                                            context.getString(
                                                                                R.string.plugin_updates_found_toast,
                                                                                availableCount,
                                                                            ),
                                                                        )
                                                                    } else {
                                                                        toastController.showInfo(
                                                                            context.getString(R.string.plugin_updates_none_toast),
                                                                        )
                                                                    }
                                                                }
                                                            },
                                                            enabled = !isCheckingPluginUpdates && hasUrlInstalledPlugins,
                                                            loading = isCheckingPluginUpdates,
                                                            style = MochiButtonStyle.Tonal,
                                                            minHeight = 30.dp,
                                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                                            modifier = Modifier.testTag("plugin_check_updates_btn"),
                                                        ) {
                                                            Text(
                                                                text = stringResource(
                                                                    if (isCheckingPluginUpdates) {
                                                                        R.string.plugin_checking_updates
                                                                    } else {
                                                                        R.string.plugin_check_updates_action
                                                                    },
                                                                ),
                                                                style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
                                                                color = if (hasUrlInstalledPlugins) colors.brandText else colors.labelTertiary,
                                                                maxLines = 1,
                                                            )
                                                        }
                                                    }
                                                }
                                                PluginImportActionsCard(
                                                    isParsing = pluginImportState.isLoading && pluginImportState.origin == PluginImportOrigin.STANDARD,
                                                    errorMessage = pluginImportState.errorMessage.takeIf { pluginImportState.origin == PluginImportOrigin.STANDARD },
                                                    onImportFile = { pluginFilePicker.launch(PLUGIN_SCRIPT_MIME_TYPES) },
                                                    onImportUrl = {
                                                        pluginViewModel.clearImportError()
                                                        showPluginUrlDialog = true
                                                    },
                                                    onDismissError = pluginViewModel::clearImportError,
                                                )
                                                if (installedPlugins.isNotEmpty()) {
                                                    WeiloMochiListCard(modifier = Modifier.fillMaxWidth()) {
                                                        installedPlugins.forEach { plugin ->
                                                            val badgeStatus = buildList {
                                                                if (plugin.isLxEnhancer) {
                                                                    add(stringResource(R.string.plugin_enhancer_badge_label))
                                                                } else if (!plugin.enabled) {
                                                                    add(stringResource(R.string.plugin_disabled_badge))
                                                                } else if (plugin.authState.loggedIn) {
                                                                    val nick = plugin.authState.account?.nickname?.takeIf { it.isNotBlank() }
                                                                    add(
                                                                        if (nick != null) {
                                                                            stringResource(R.string.plugin_auth_status_signed_in, nick)
                                                                        } else {
                                                                            stringResource(R.string.plugin_logged_in_badge)
                                                                        },
                                                                    )
                                                                } else {
                                                                    add(stringResource(R.string.plugin_not_logged_in_badge))
                                                                }
                                                                plugin.version?.takeIf { it.isNotBlank() }?.let { add("v$it") }
                                                                if (plugin.hasAvailableUpdate) {
                                                                    plugin.availableUpdateVersion?.let { nextVer ->
                                                                        add("→ v$nextVer")
                                                                    }
                                                                }
                                                            }.joinToString(" · ")
                                                            WeiloMochiListRow(
                                                                title = plugin.name,
                                                                subtitle = badgeStatus,
                                                                chevron = true,
                                                                leading = {
                                                                    PluginIconBadge(
                                                                        iconFilePath = plugin.iconFilePath,
                                                                        size = 30.dp,
                                                                        isEnhancer = plugin.isLxEnhancer,
                                                                        enabled = plugin.enabled,
                                                                        cacheKeyToken = plugin.updatedAtEpochMs.toString(),
                                                                        modifier = Modifier.testTag("installed_plugin_icon_${plugin.pluginId}"),
                                                                    )
                                                                },
                                                                trailing = if (plugin.hasAvailableUpdate) {
                                                                    {
                                                                        Text(
                                                                            text = stringResource(R.string.plugin_update_available_badge),
                                                                            style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
                                                                            color = colors.brandText,
                                                                            modifier = Modifier
                                                                                .testTag("plugin_update_badge_${plugin.pluginId}")
                                                                                .clip(AmHardwareShapes.Capsule)
                                                                                .background(colors.brandContainer, AmHardwareShapes.Capsule)
                                                                                .padding(horizontal = 8.dp, vertical = 3.dp),
                                                                        )
                                                                    }
                                                                } else {
                                                                    null
                                                                },
                                                                onClick = { editPluginId = plugin.pluginId },
                                                                modifier = Modifier.testTag("installed_plugin_row_${plugin.pluginId}"),
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    if (servers.isEmpty()) {
                                        item(key = "empty_sources_card") {
                                            ServerFormCard {
                                                Text(
                                                    text = stringResource(R.string.server_settings_empty_title),
                                                    style = AmTheme.typography.headline,
                                                    color = colors.labelPrimary,
                                                )
                                                Text(
                                                    text = stringResource(R.string.server_settings_empty_body),
                                                    style = AmTheme.typography.subhead,
                                                    color = colors.labelSecondary,
                                                )
                                            }
                                        }
                                    }

                                    formState.errorMessage?.let { message ->
                                        item(key = "server_management_error") { ServerFormError(message) }
                                    }
                                }

                                SettingsSubPageFloatingHeader(
                                    title = stringResource(R.string.server_settings_title),
                                    onBack = goBack,
                                    backTestTag = "server_back_button",
                                    backEnabled = !formState.isSubmitting,
                                    topBarBackdrop = overviewTopBarBackdrop,
                                    canSampleBackdrop = {
                                        !isNavTransitioning &&
                                            !confirmationVisible &&
                                            !hasOverlay &&
                                            isOverviewScrolled
                                    },
                                    trailingAction = {
                                        var latestAddBounds by remember { mutableStateOf<Rect?>(null) }
                                        LiquidGlassCircleButton(
                                            onClick = {
                                                if (!MochiReopenSuppression.isSuppressed(latestAddBounds)) {
                                                    addSourceAnchorBounds = latestAddBounds
                                                    showAddSourceMenu = true
                                                }
                                            },
                                            contentDescription = stringResource(R.string.server_settings_add_source),
                                            size = DetailCornerChromeMetrics.ControlHeight,
                                            enabled = !formState.isSubmitting,
                                            style = if (colors.isDark) LiquidGlassStyle.ON_ARTWORK else LiquidGlassStyle.CLEAR,
                                            backdrop = overviewTopBarBackdrop,
                                            allowVerticalScrollYield = false,
                                            canSampleBackdrop = {
                                                !isNavTransitioning &&
                                                    !confirmationVisible &&
                                                    !hasOverlay &&
                                                    isOverviewScrolled
                                            },
                                            modifier = Modifier
                                                .align(Alignment.CenterEnd)
                                                .testTag("add_source_button")
                                                .onGloballyPositioned { coords ->
                                                    if (coords.isAttached) {
                                                        val rect = coords.boundsInWindow().takeIf { !it.isEmpty }
                                                        latestAddBounds = rect
                                                        addSourceAnchorBounds = rect
                                                    }
                                                }
                                                .graphicsLayer {
                                                    alpha = if (addSourceController.isTriggerHidden) 0f else 1f
                                                },
                                        ) {
                                            WeiloMochiIcon(
                                                spec = WeiloMochiIcons.Add,
                                                tint = if (!formState.isSubmitting) colors.labelPrimary else colors.labelTertiary,
                                                size = 21.dp,
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // "+ Add Source" Liquid Glass chooser overlay (Remote Server / Local Folder / Plugins / Import Backup)
            AddSourceChooserOverlay(
                visible = showAddSourceMenu,
                showPluginImport = pluginViewModel != null,
                showBackupImport = onImportBackup != null,
                backdrop = backdrop,
                anchorBoundsInWindow = addSourceAnchorBounds,
                controller = addSourceController,
                onAddRemote = {
                    showAddSourceMenu = false
                    onClearForm()
                    showAddServer = true
                },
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
            )

            // Plugin URL import & pre-import confirmation dialogs (100% Mochi)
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
                        val wasUpdate = pluginImportState.isPendingUpdate
                        pluginViewModel.confirmPendingImport(activateIfFirstSource = true) { installed ->
                            if (wasUpdate) {
                                toastController.showSuccess(
                                    context.getString(R.string.plugin_detail_update_success, installed.version ?: ""),
                                )
                            } else {
                                toastController.showSuccess(
                                    context.getString(R.string.plugin_import_success, installed.name),
                                )
                            }
                        }
                    },
                    onDismiss = pluginViewModel::dismissImportPreview,
                )
                PluginAuthSheet(
                    visible = quickAuthPlugin != null,
                    plugin = quickAuthPlugin,
                    onDismissRequest = { quickAuthPluginId = null },
                    onStartQrLogin = pluginViewModel::startQrLogin,
                    onPollQrLogin = pluginViewModel::pollQrLogin,
                    onSubmitWebAuthCookies = pluginViewModel::submitWebAuthCookies,
                    onLoadUserVariables = pluginViewModel::getUserVariables,
                    onSaveUserVariables = pluginViewModel::saveUserVariables,
                    onRefreshAuthStatus = pluginViewModel::refreshAuthStatus,
                    onLogout = pluginViewModel::logoutPlugin,
                    onAuthChanged = {
                        quickAuthPlugin?.let { onPluginAuthChanged(it.serverId) }
                    },
                )
            }

            // Active remote server quick route picker ("换线")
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
        }
    }
        }
    }
}

/**
 * Unified music source card:
 * - Tapping the card body directly opens the source's Detail & Route Management screen.
 * - Active remote server displays a clear "换线" quick-route action on the right.
 * - Inactive sources display an explicit "切换" button on the right.
 */
@Composable
private fun ServerOverviewCard(
    server: ServerConfig,
    runtime: ServerRouteRuntimeState?,
    isActive: Boolean,
    enabled: Boolean,
    pluginMeta: InstalledPlugin? = null,
    isQuickRouteTriggerHidden: Boolean = false,
    onQuickRouteBoundsChanged: ((Rect?) -> Unit)? = null,
    onOpenDetail: () -> Unit,
    onSwitchServer: () -> Unit,
    onQuickRoutePicker: (Rect?) -> Unit,
    onOpenPluginAuth: (() -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val cardShape = remember { MochiRoundedRectangle(26.dp) }
    val cardContainer = weiloMochiListColors().container
    var quickRouteBounds by remember { mutableStateOf<Rect?>(null) }
    val dotColor = healthToneColor(resolveServerHealthTone(server, runtime))
    val subtitle = when {
        server.isLocalFolder -> {
            val entries = remember(server.primaryUrl) { LocalFolderManifestCodec.decode(server.primaryUrl) }
            val enabledCount = entries.count { it.enabled }
            val pathSummary = LocalFolderLibraryManager.formatFolderSubtitle(server.primaryUrl)
            if (entries.isEmpty()) {
                stringResource(R.string.server_settings_local_unconfigured_hint)
            } else {
                "${stringResource(R.string.server_settings_local)} · $enabledCount/${entries.size} · $pathSummary"
            }
        }
        server.isPlugin -> {
            buildList {
                add(stringResource(R.string.plugin_section_header))
                pluginMeta?.version?.takeIf { it.isNotBlank() }?.let { add("v$it") }
                if (pluginMeta?.authState?.loggedIn == true) {
                    val nick = pluginMeta.authState.account?.nickname?.takeIf { it.isNotBlank() }
                    add(
                        if (nick != null) {
                            stringResource(R.string.plugin_auth_status_signed_in, nick)
                        } else {
                            stringResource(R.string.plugin_logged_in_badge)
                        },
                    )
                }
            }.joinToString(" · ")
        }
        else -> {
            formatRemoteOverviewSubtitle(
                server = server,
                runtime = runtime,
                routeModeLabel = routeModeLabel(server.routeMode),
                routesCountLabel = stringResource(
                    R.string.server_routes_count_summary,
                    server.resolvedEndpoints().size.coerceAtLeast(1),
                ),
            )
        }
    }

    val showTypeBadge = server.isLocalFolder || server.isPlugin
    val showUpdateBadge = pluginMeta?.hasAvailableUpdate == true
    val hasStatusBadges = showTypeBadge || isActive || showUpdateBadge

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(cardContainer, cardShape)
            .border(
                width = if (isActive) 1.dp else 0.5.dp,
                color = if (isActive) colors.brandPrimary.copy(alpha = 0.60f) else colors.glassBorderHighlight,
                shape = cardShape,
            )
            .padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .testTag("server_row_${server.id.value}")
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClickLabel = stringResource(
                        if (server.isLocalFolder) R.string.server_settings_local_edit else R.string.server_settings_edit,
                    ),
                    onClick = onOpenDetail,
                )
                .padding(start = 16.dp, end = 10.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (server.isPlugin) {
                PluginIconBadge(
                    iconFilePath = pluginMeta?.iconFilePath,
                    size = 36.dp,
                    isEnhancer = pluginMeta?.isLxEnhancer == true,
                    enabled = pluginMeta?.enabled != false,
                    cacheKeyToken = pluginMeta?.updatedAtEpochMs?.toString(),
                    modifier = Modifier.testTag("server_card_plugin_icon_${server.id.value}"),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor, CircleShape),
                    )
                    Text(
                        text = server.name,
                        style = AmTheme.typography.headline,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (hasStatusBadges) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (showTypeBadge) {
                            Text(
                                text = stringResource(
                                    if (server.isPlugin) R.string.plugin_badge_label else R.string.server_settings_local,
                                ),
                                style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.Medium),
                                color = colors.labelSecondary,
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(AmHardwareShapes.Capsule)
                                    .background(colors.surfaceElevated, AmHardwareShapes.Capsule)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                        if (isActive) {
                            Text(
                                text = stringResource(R.string.server_settings_active),
                                style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.brandText,
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(AmHardwareShapes.Capsule)
                                    .background(colors.brandContainer, AmHardwareShapes.Capsule)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                        if (showUpdateBadge && pluginMeta != null) {
                            Text(
                                text = stringResource(R.string.plugin_update_available_badge),
                                style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.brandText,
                                maxLines = 1,
                                modifier = Modifier
                                    .testTag("server_card_plugin_update_badge_${pluginMeta.pluginId}")
                                    .clip(AmHardwareShapes.Capsule)
                                    .background(colors.brandContainer, AmHardwareShapes.Capsule)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Text(
                    text = subtitle,
                    style = AmTheme.typography.caption1.tabularNumbers,
                    color = colors.labelSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        when {
            !isActive -> {
                WeiloMochiButton(
                    onClick = onSwitchServer,
                    enabled = enabled,
                    style = MochiButtonStyle.Tonal,
                    minHeight = 34.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    yieldToScroll = true,
                    modifier = Modifier.testTag("server_switch_${server.id.value}"),
                ) {
                    Text(
                        text = stringResource(R.string.server_settings_switch),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = if (enabled) colors.brandText else colors.labelTertiary,
                    )
                }
            }
            server.isPlugin && onOpenPluginAuth != null -> {
                WeiloMochiButton(
                    onClick = onOpenPluginAuth,
                    enabled = enabled,
                    style = MochiButtonStyle.Tonal,
                    minHeight = 34.dp,
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp),
                    yieldToScroll = true,
                    modifier = Modifier.testTag("server_plugin_auth_${server.id.value}"),
                ) {
                    Text(
                        text = stringResource(R.string.plugin_detail_login_action),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = if (enabled) colors.brandText else colors.labelTertiary,
                    )
                }
            }
            server.isSubsonic -> {
                WeiloMochiButton(
                    onClick = { onQuickRoutePicker(quickRouteBounds) },
                    enabled = enabled,
                    style = MochiButtonStyle.Tonal,
                    minHeight = 34.dp,
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp),
                    yieldToScroll = true,
                    modifier = Modifier
                        .testTag("server_quick_route_${server.id.value}")
                        .onGloballyPositioned { coords ->
                            if (coords.isAttached) {
                                val rect = coords.boundsInWindow().takeIf { !it.isEmpty }
                                quickRouteBounds = rect
                                onQuickRouteBoundsChanged?.invoke(rect)
                            }
                        }
                        .graphicsLayer { alpha = if (isQuickRouteTriggerHidden) 0f else 1f },
                ) {
                    Text(
                        text = stringResource(R.string.server_settings_switch_route),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = if (enabled) colors.brandText else colors.labelTertiary,
                    )
                }
            }
            else -> {
                WeiloMochiIcon(
                    spec = WeiloMochiIcons.ChevronForward,
                    tint = colors.labelTertiary,
                    size = 16.dp,
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun PluginImportActionsCard(
    isParsing: Boolean,
    errorMessage: String?,
    onImportFile: () -> Unit,
    onImportUrl: () -> Unit,
    onDismissError: () -> Unit,
) {
    val colors = AmTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        WeiloMochiListCard(
            modifier = Modifier.fillMaxWidth(),
            showDividers = false,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WeiloMochiButton(
                        onClick = onImportFile,
                        enabled = !isParsing,
                        style = MochiButtonStyle.Filled,
                        minHeight = 42.dp,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("plugin_import_local_btn"),
                    ) {
                        WeiloMochiIcon(
                            spec = WeiloMochiIcons.DocumentText,
                            size = 16.dp,
                            tint = colors.onBrandPrimary,
                        )
                        Text(
                            text = stringResource(R.string.plugin_add_from_file),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onBrandPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    WeiloMochiButton(
                        onClick = onImportUrl,
                        enabled = !isParsing,
                        style = MochiButtonStyle.Tonal,
                        minHeight = 42.dp,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("plugin_import_url_btn"),
                    ) {
                        WeiloMochiIcon(
                            spec = WeiloMochiIcons.Link,
                            size = 16.dp,
                            tint = colors.brandText,
                        )
                        Text(
                            text = stringResource(R.string.plugin_add_from_url),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.brandText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (isParsing) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WeiloMochiActivityIndicator(size = 16.dp, color = colors.brandPrimary)
                        Text(
                            text = stringResource(R.string.plugin_import_parsing),
                            style = AmTheme.typography.caption1,
                            color = colors.labelSecondary,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
        }
        if (!errorMessage.isNullOrBlank()) {
            WeiloMochiTipBanner(
                title = errorMessage,
                tone = WeiloTipBannerTone.Error,
                onDismiss = onDismissError,
            )
        }
    }
}

@Composable
private fun AddSourceChooserOverlay(
    visible: Boolean,
    showPluginImport: Boolean,
    showBackupImport: Boolean,
    backdrop: LiquidBackdrop?,
    anchorBoundsInWindow: Rect?,
    controller: MochiAnchoredMenuController,
    onAddRemote: () -> Unit,
    onAddLocal: () -> Unit,
    onAddPluginFile: () -> Unit,
    onAddPluginUrl: () -> Unit,
    onImportBackup: () -> Unit,
    onDismiss: () -> Unit,
) {
    val amColors = AmTheme.colors
    val palette = LocalLiquidGlassPalette.current
    val tokens = remember(amColors.isDark, palette) {
        resolveAmContextMenuSurfaceTokens(isDarkSurface = amColors.isDark, glassPalette = palette)
    }
    val externalBackdrop = remember(backdrop) {
        backdrop?.let { mochiBackdropFromRaw(it.asRawBackdrop()) { it.backdropEpoch() } }
    }
    val title = stringResource(R.string.server_settings_add_source)
    val commit: (String) -> Unit = { target ->
        controller.recordDismiss(anchorBoundsInWindow)
        when (target) {
            AddSourceTargetRemote -> onAddRemote()
            AddSourceTargetLocal -> onAddLocal()
            AddSourceTargetPluginFile -> onAddPluginFile()
            AddSourceTargetPluginUrl -> onAddPluginUrl()
            AddSourceTargetBackup -> onImportBackup()
        }
    }

    MochiAnchoredMenuOverlay(
        visible = visible,
        onDismissRequest = onDismiss,
        anchorBoundsInWindow = anchorBoundsInWindow,
        anchorYFraction = 0.24f,
        openMode = MochiOpenMode.Cover,
        align = MochiAlign.End,
        anchorGap = 0.dp,
        panelWidth = 304.dp,
        externalBackdrop = externalBackdrop,
        isDarkSurfaceOverride = amColors.isDark,
        controller = controller,
        scrimTestTag = "add_source_chooser_scrim",
        panelTestTag = "add_source_chooser_panel",
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { paneTitle = title }
                .padding(vertical = 8.dp),
        ) {
            Text(
                text = title,
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                color = tokens.labelSecondary,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .semantics { heading() },
            )
            AddSourceOptionRow(
                target = AddSourceTargetRemote,
                tag = "add_server_button",
                label = stringResource(R.string.server_settings_add_source_remote),
                textColor = tokens.labelPrimary,
                onClick = commit,
            )
            AmHairlineDivider(
                startIndent = 14.dp,
                endIndent = 14.dp,
                color = tokens.dividerColor,
            )
            AddSourceOptionRow(
                target = AddSourceTargetLocal,
                tag = "add_local_folder_button",
                label = stringResource(R.string.server_settings_add_source_local),
                textColor = tokens.labelPrimary,
                onClick = commit,
            )
            if (showPluginImport) {
                AmHairlineDivider(
                    startIndent = 14.dp,
                    endIndent = 14.dp,
                    color = tokens.dividerColor,
                )
                AddSourceOptionRow(
                    target = AddSourceTargetPluginFile,
                    tag = "add_plugin_file_button",
                    label = stringResource(R.string.plugin_add_from_file),
                    textColor = tokens.labelPrimary,
                    onClick = commit,
                )
                AmHairlineDivider(
                    startIndent = 14.dp,
                    endIndent = 14.dp,
                    color = tokens.dividerColor,
                )
                AddSourceOptionRow(
                    target = AddSourceTargetPluginUrl,
                    tag = "add_plugin_url_button",
                    label = stringResource(R.string.plugin_add_from_url),
                    textColor = tokens.labelPrimary,
                    onClick = commit,
                )
            }
            if (showBackupImport) {
                AmHairlineDivider(
                    startIndent = 14.dp,
                    endIndent = 14.dp,
                    color = tokens.dividerColor,
                )
                AddSourceOptionRow(
                    target = AddSourceTargetBackup,
                    tag = "add_source_import_backup_button",
                    label = stringResource(R.string.server_settings_add_source_backup),
                    textColor = amColors.brandText,
                    onClick = commit,
                )
            }
        }
    }
}

@Composable
private fun AddSourceOptionRow(
    target: String,
    tag: String,
    label: String,
    textColor: Color,
    onClick: (String) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .heightIn(min = 48.dp)
            .testTag(tag)
            .mochiMenuTarget(
                key = target,
                enabled = true,
                onSelect = { onClick(target) },
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = { onClick(target) },
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = label,
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
            color = textColor,
        )
    }
}

/**
 * Thread-safe single-execution guard for dangerous confirmation overlays.
 *
 * Ensures at most one terminal action (confirm or cancel/dismiss) can execute per presentation
 * even under rapid double-taps, while rejecting confirm attempts during [isSubmitting] without
 * consuming the guard.
 */
internal class ConfirmationActionGuard {
    private val committed = AtomicBoolean(false)

    val isCommitted: Boolean
        get() = committed.get()

    fun tryConfirm(isVisible: Boolean, isSubmitting: Boolean): Boolean {
        if (!isVisible || isSubmitting) return false
        return committed.compareAndSet(false, true)
    }

    fun tryDismiss(isVisible: Boolean): Boolean {
        if (!isVisible) return false
        return committed.compareAndSet(false, true)
    }
}

@Immutable
internal data class ServerConfirmation(
    val titleRes: Int,
    val bodyRes: Int,
    val name: String,
    val actionRes: Int = R.string.server_settings_confirm_delete,
    val titleText: String? = null,
    val bodyText: String? = null,
    val actionText: String? = null,
    val cancelText: String? = null,
    val bodyFormatArgs: List<Any> = emptyList(),
    val holdToConfirm: Boolean = true,
) {
    companion object {
        fun deleteLibrary(name: String) = ServerConfirmation(
            R.string.server_settings_delete_server_title,
            R.string.server_settings_delete_server_body,
            name,
            holdToConfirm = true,
        )

        fun deleteLibraryWithImpact(
            name: String,
            impact: ServerRemovalImpact,
        ) = ServerConfirmation(
            titleRes = R.string.server_settings_delete_server_title,
            bodyRes = R.string.server_settings_delete_server_impact_body,
            name = name,
            bodyFormatArgs = listOf(
                name,
                impact.offlineDownloadCount,
                impact.devicePlaylistCount,
                impact.pendingSyncCount,
            ),
            holdToConfirm = true,
        )

        fun text(
            title: String,
            body: String,
            actionLabel: String,
            cancelLabel: String? = null,
            holdToConfirm: Boolean = true,
        ) = ServerConfirmation(
            titleRes = 0,
            bodyRes = 0,
            name = "",
            actionRes = 0,
            titleText = title,
            bodyText = body,
            actionText = actionLabel,
            cancelText = cancelLabel,
            holdToConfirm = holdToConfirm,
        )
    }
}

@Composable
internal fun ServerConfirmationHost(
    confirmation: ServerConfirmation?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    isSubmitting: Boolean = false,
    content: @Composable (confirmationVisible: Boolean) -> Unit,
) {
    var rendered by remember { mutableStateOf<ServerConfirmation?>(null) }
    if (confirmation != null) rendered = confirmation
    val activeConfirmation = confirmation ?: rendered
    val visible = confirmation != null
    Box(modifier) {
        val contentSemantics = if (visible) Modifier.clearAndSetSemantics {} else Modifier
        Box(Modifier.fillMaxSize().then(contentSemantics)) {
            content(visible)
        }
        if (activeConfirmation != null) {
            ProvideWeiloMochiBackdrop(backdrop) {
                CompositionLocalProvider(LocalLiquidBackdrop provides backdrop) {
                    ServerDestructiveDialog(
                        confirmation = activeConfirmation,
                        visible = visible,
                        isSubmitting = isSubmitting,
                        onDismiss = onDismiss,
                        onConfirm = onConfirm,
                    )
                }
            }
        }
    }
}

@Composable
private fun ServerDestructiveDialog(
    confirmation: ServerConfirmation,
    visible: Boolean,
    isSubmitting: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val title = confirmation.titleText ?: stringResource(confirmation.titleRes)
    val body = confirmation.bodyText ?: if (confirmation.bodyFormatArgs.isNotEmpty()) {
        stringResource(confirmation.bodyRes, *confirmation.bodyFormatArgs.toTypedArray())
    } else {
        stringResource(confirmation.bodyRes, confirmation.name)
    }
    val cancelLabel = confirmation.cancelText ?: stringResource(R.string.server_settings_cancel)
    val actionLabel = confirmation.actionText ?: stringResource(confirmation.actionRes)
    val actionGuard = remember(confirmation, visible) { ConfirmationActionGuard() }
    var actionCommitted by remember(confirmation, visible) { mutableStateOf(false) }
    val currentVisible by rememberUpdatedState(visible)
    val currentIsSubmitting by rememberUpdatedState(isSubmitting)
    val currentOnConfirm by rememberUpdatedState(onConfirm)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val confirmEnabled = visible && !isSubmitting && !actionCommitted
    val cancelEnabled = visible && !actionCommitted

    val handleDismiss: () -> Unit = {
        if (actionGuard.tryDismiss(isVisible = currentVisible)) {
            actionCommitted = true
            currentOnDismiss()
        }
    }
    val handleConfirm: () -> Unit = {
        if (actionGuard.tryConfirm(isVisible = currentVisible, isSubmitting = currentIsSubmitting)) {
            actionCommitted = true
            currentOnConfirm()
        }
    }

    WeiloMochiDialog(
        visible = visible,
        onDismissRequest = handleDismiss,
        title = title,
        message = body,
        dismissOnOutsideTap = cancelEnabled,
        dismissOnBack = cancelEnabled,
        modifier = Modifier.testTag("server_delete_confirmation"),
        actions = listOf(
            weiloDialogAction(
                label = cancelLabel,
                role = MochiDialogActionRole.Cancel,
                enabled = cancelEnabled,
                onClick = handleDismiss,
            ),
            weiloDialogAction(
                label = actionLabel,
                role = MochiDialogActionRole.Destructive,
                holdToConfirm = confirmation.holdToConfirm,
                enabled = confirmEnabled,
                onClick = handleConfirm,
            ),
        ),
    )
}
