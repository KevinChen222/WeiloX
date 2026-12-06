package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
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
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuSurfaceTokens
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuAnchor
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuOverlayHost
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTarget
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.local.ConfirmedLocalFolderRemoval
import com.amplayer.navidrome.ui.server.LocalSourceDetailScreen
import com.amplayer.navidrome.ui.server.QuickRoutePickerOverlay
import com.amplayer.navidrome.ui.server.ServerRemovalImpact
import com.amplayer.navidrome.ui.server.formatRemoteOverviewSubtitle
import com.amplayer.navidrome.ui.server.healthToneColor
import com.amplayer.navidrome.ui.server.resolveServerHealthTone
import com.amplayer.navidrome.ui.server.routeModeLabel
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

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
private const val AddSourceTargetBackup = "add_source_backup"

@Composable
fun ServerManagementScreen(
    servers: ImmutableList<ServerConfig>,
    activeServerId: ServerId?,
    formState: ServerFormUiState,
    onBack: () -> Unit,
    onSubmitDraft: (ServerDraft, ServerMusicFolderSelection?) -> Unit,
    onConfirmTofuCert: () -> Unit,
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
    onConfirmTofuCertWithDone: ((() -> Unit) -> Unit)? = null,
    onLoadMusicFolders: (ServerId) -> Unit = {},
    routeRuntimeStates: Map<ServerId, ServerRouteRuntimeState> = emptyMap(),
    probingServerIds: Set<ServerId> = emptySet(),
    onSubmitDraftWithActivation: ((ServerDraft, ServerMusicFolderSelection?, Boolean, () -> Unit) -> Unit)? = null,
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
) {
    var showAddServer by rememberSaveable { mutableStateOf(false) }
    var showAddSourceMenu by rememberSaveable { mutableStateOf(false) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var routePickerServerId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var resetId by rememberSaveable { mutableStateOf<String?>(null) }

    val editing = servers.firstOrNull { it.id.value == editId }
    val routePickerServer = servers.firstOrNull { it.id.value == routePickerServerId && !it.isLocalFolder }
    val deleting = servers.firstOrNull { it.id.value == deleteId }
    val resetting = servers.firstOrNull { it.id.value == resetId && it.isLocalFolder }
    val remoteEditId = editing?.takeUnless { it.isLocalFolder }?.id

    // Pop back cleanly if the currently viewed server was removed externally (e.g. via ServerRemovalOverlayHost).
    LaunchedEffect(editId, servers) {
        if (editId != null && servers.none { it.id.value == editId }) {
            editId = null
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
                showAddServer || editId != null -> {
                    showAddServer = false
                    editId = null
                }
                else -> onBack()
            }
        }
    }
    BackHandler(
        enabled = deleting == null && resetting == null && !showAddSourceMenu && routePickerServer == null,
        onBack = goBack,
    )

    val context = LocalContext.current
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

    // Remote Add / Detail & Multi-Route Management page
    if (showAddServer || editing?.isLocalFolder == false) {
        key(editing?.id?.value) {
            AddServerScreen(
                formState = formState,
                onBack = goBack,
                onSubmitDraft = onSubmitDraft,
                onConfirmTofuCert = {
                    val confirmWithDone = onConfirmTofuCertWithDone
                    if (confirmWithDone != null) {
                        confirmWithDone {
                            showAddServer = false
                            editId = null
                        }
                    } else {
                        onConfirmTofuCert()
                    }
                },
                onDismissTofuCert = onDismissTofuCert,
                modifier = modifier,
                server = editing,
                onTestDraft = onTestDraft,
                onInputChanged = onFormInputChanged ?: onClearForm,
                onDelete = {
                    editing?.let { onDeleteServer(it.id) }
                    editId = null
                },
                existingServerCount = servers.size,
                runtimeState = editing?.let { routeRuntimeStates[it.id] },
                isServerProbing = editing?.id in probingServerIds,
                onSubmitDraftWithActivation = onSubmitDraftWithActivation?.let { submitFn ->
                    { draft, folder, activateImmediately ->
                        submitFn(draft, folder, activateImmediately) {
                            showAddServer = false
                            editId = null
                        }
                    }
                },
                onUpdateRouteSelection = onUpdateRouteSelection,
                onProbeServerEndpoints = onProbeServerEndpoints,
                onProbeDraftEndpoints = onProbeDraftEndpoints,
                onPromptEndpointTofu = onPromptEndpointTofu,
                onRequestServerRemoval = onRequestServerRemoval,
                onSetBackgroundCatalogSyncEnabled = onSetBackgroundCatalogSyncEnabled,
            )
        }
        return
    }

    val colors = AmTheme.colors
    val backdrop = rememberLiquidBackdrop()
    val hasOverlay = deleting != null || resetting != null || showAddSourceMenu || routePickerServer != null

    val activeServer = servers.firstOrNull { it.id == activeServerId }
    val otherServers = remember(servers, activeServerId) {
        servers.filterNot { it.id == activeServerId }
    }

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
                    .liquidGlassSource(backdrop, enabled = confirmationVisible || hasOverlay),
            ) {
                if (editing != null && editing.isLocalFolder) {
                    val localFolders = localFoldersProvider(editing.id)
                    LocalSourceDetailScreen(
                        server = editing,
                        isActive = editing.id == activeServerId,
                        folders = localFolders,
                        isScanning = isLocalScanning && editing.id == activeServerId,
                        isSubmitting = formState.isSubmitting,
                        errorMessage = formState.errorMessage,
                        confirmedLocalFolderRemoval = confirmedLocalFolderRemoval,
                        onBack = goBack,
                        onSelectAsActive = { onSelectServer(editing.id) },
                        onAddFolder = { folderUri -> onAppendLocalFolder(folderUri, editing.id) },
                        onToggleFolderEnabled = { folderUri, next ->
                            onToggleLocalFolderEnabled(editing.id, folderUri, next)
                        },
                        onRemoveFolder = { folderUri -> onRemoveLocalFolder(editing.id, folderUri) },
                        onRescan = { onRescanLocalFolder(editing) },
                        onRequestResetAllFolders = { resetId = editing.id.value },
                        onRequestRemoveSource = {
                            if (onRequestServerRemoval != null) {
                                onRequestServerRemoval(editing.id)
                            } else {
                                deleteId = editing.id.value
                            }
                        },
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.bgGroupedPrimary)
                            .statusBarsPadding()
                            .navigationBarsPadding(),
                    ) {
                        ServerOverviewTopBar(
                            title = stringResource(R.string.server_settings_title),
                            onBack = goBack,
                            backEnabled = !formState.isSubmitting,
                            onAddSource = if (!formState.isSubmitting) {
                                { showAddSourceMenu = true }
                            } else {
                                null
                            },
                        )
                        HorizontalDivider(thickness = 0.5.dp, color = colors.separatorHairline)

                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .testTag("server_management_list"),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            if (backupStatusContent != null) {
                                item(key = "server_backup_status") {
                                    backupStatusContent()
                                }
                            }

                            if (activeServer != null) {
                                item(key = "active_source_header") {
                                    Text(
                                        text = stringResource(R.string.server_settings_section_active),
                                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.labelSecondary,
                                        modifier = Modifier.padding(horizontal = 4.dp),
                                    )
                                }
                                item(key = "active_${activeServer.id.value}") {
                                    ServerOverviewCard(
                                        server = activeServer,
                                        runtime = routeRuntimeStates[activeServer.id],
                                        isActive = true,
                                        enabled = !formState.isSubmitting,
                                        onOpenDetail = {
                                            onClearForm()
                                            editId = activeServer.id.value
                                        },
                                        onSwitchServer = {},
                                        onQuickRoutePicker = {
                                            routePickerServerId = activeServer.id.value
                                        },
                                    )
                                }
                            }

                            if (otherServers.isNotEmpty()) {
                                item(key = "other_sources_header") {
                                    Text(
                                        text = stringResource(R.string.server_settings_section_others),
                                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.labelSecondary,
                                        modifier = Modifier.padding(horizontal = 4.dp),
                                    )
                                }
                                items(otherServers, key = { it.id.value }) { server ->
                                    ServerOverviewCard(
                                        server = server,
                                        runtime = routeRuntimeStates[server.id],
                                        isActive = false,
                                        enabled = !formState.isSubmitting,
                                        onOpenDetail = {
                                            onClearForm()
                                            editId = server.id.value
                                        },
                                        onSwitchServer = { onSelectServer(server.id) },
                                        onQuickRoutePicker = {},
                                    )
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
                    }
                }
            }

            // "+ Add Source" Liquid Glass chooser overlay (Remote Server / Local Folder / Import Backup)
            AddSourceChooserOverlay(
                visible = showAddSourceMenu,
                showBackupImport = onImportBackup != null,
                backdrop = backdrop,
                onAddRemote = {
                    showAddSourceMenu = false
                    onClearForm()
                    showAddServer = true
                },
                onAddLocal = {
                    showAddSourceMenu = false
                    pickFolder()
                },
                onImportBackup = {
                    showAddSourceMenu = false
                    onImportBackup?.invoke()
                },
                onDismiss = { showAddSourceMenu = false },
            )

            // Active remote server quick route picker ("换线")
            QuickRoutePickerOverlay(
                server = routePickerServer,
                runtimeState = routePickerServer?.let { routeRuntimeStates[it.id] },
                isProbing = routePickerServer?.id in probingServerIds,
                backdrop = backdrop,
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

private val ServerCardShape = ContinuousRoundedRectangle(18.dp)

@Composable
private fun ServerOverviewTopBar(
    title: String,
    onBack: () -> Unit,
    backEnabled: Boolean,
    onAddSource: (() -> Unit)?,
) {
    val colors = AmTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .background(colors.surfaceCard)
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .height(48.dp)
                .testTag("server_back_button")
                .clickable(enabled = backEnabled, role = Role.Button, onClick = onBack)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val backTint = if (backEnabled) colors.brandText else colors.labelTertiary
            Image(
                painter = rememberVectorPainter(WeiloMochiIcons.chevronBack()),
                contentDescription = null,
                colorFilter = ColorFilter.tint(backTint),
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.server_settings_back),
                style = AmTheme.typography.headline,
                color = backTint,
            )
        }
        Text(
            text = title,
            style = AmTheme.typography.navInlineTitle,
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 88.dp),
        )
        if (onAddSource != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .testTag("add_source_button")
                    .clip(ContinuousCapsule)
                    .background(colors.brandContainer, ContinuousCapsule)
                    .clickable(role = Role.Button, onClick = onAddSource)
                    .padding(horizontal = 11.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.server_settings_add_source),
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.brandText,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Emby-style music source card:
 * - Tapping the card body directly opens the source's Detail & Route Management screen.
 * - Active remote server displays a clear "换线" quick-route capsule on the right.
 * - Inactive sources display an explicit "切换" button on the right.
 * - Zero hidden long-press gestures, zero protocol jargon, zero row-level delete buttons.
 */
@Composable
private fun ServerOverviewCard(
    server: ServerConfig,
    runtime: ServerRouteRuntimeState?,
    isActive: Boolean,
    enabled: Boolean,
    onOpenDetail: () -> Unit,
    onSwitchServer: () -> Unit,
    onQuickRoutePicker: () -> Unit,
) {
    val colors = AmTheme.colors
    val dotColor = healthToneColor(resolveServerHealthTone(server, runtime))
    val subtitle = if (server.isLocalFolder) {
        val entries = remember(server.primaryUrl) { LocalFolderManifestCodec.decode(server.primaryUrl) }
        val enabledCount = entries.count { it.enabled }
        val pathSummary = LocalFolderLibraryManager.formatFolderSubtitle(server.primaryUrl)
        if (entries.isEmpty()) {
            stringResource(R.string.server_settings_local_unconfigured_hint)
        } else {
            "${stringResource(R.string.server_settings_local)} · $enabledCount/${entries.size} · $pathSummary"
        }
    } else {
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

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ServerCardShape)
            .background(
                if (isActive) colors.surfaceCard else colors.surfaceCard,
                ServerCardShape,
            )
            .border(
                width = if (isActive) 1.dp else 0.5.dp,
                color = if (isActive) colors.brandPrimary.copy(alpha = 0.65f) else colors.glassBorderHighlight,
                shape = ServerCardShape,
            )
            .padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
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
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                if (server.isLocalFolder) {
                    Text(
                        text = stringResource(R.string.server_settings_local),
                        style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.Medium),
                        color = colors.labelSecondary,
                        modifier = Modifier
                            .clip(ContinuousCapsule)
                            .background(colors.surfaceElevated, ContinuousCapsule)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
                if (isActive) {
                    Text(
                        text = stringResource(R.string.server_settings_active),
                        style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.brandText,
                        modifier = Modifier
                            .clip(ContinuousCapsule)
                            .background(colors.brandContainer, ContinuousCapsule)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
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

        when {
            !isActive -> {
                Box(
                    modifier = Modifier
                        .testTag("server_switch_${server.id.value}")
                        .clip(ContinuousCapsule)
                        .background(colors.brandContainer, ContinuousCapsule)
                        .clickable(enabled = enabled, role = Role.Button, onClick = onSwitchServer)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.server_settings_switch),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = if (enabled) colors.brandText else colors.labelTertiary,
                    )
                }
            }
            !server.isLocalFolder -> {
                Box(
                    modifier = Modifier
                        .testTag("server_quick_route_${server.id.value}")
                        .clip(ContinuousCapsule)
                        .background(colors.brandContainer, ContinuousCapsule)
                        .clickable(enabled = enabled, role = Role.Button, onClick = onQuickRoutePicker)
                        .padding(horizontal = 13.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.server_settings_switch_route),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = if (enabled) colors.brandText else colors.labelTertiary,
                    )
                }
            }
            else -> {
                Icon(
                    imageVector = AmIcons.ChevronRight,
                    contentDescription = null,
                    tint = colors.labelTertiary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun AddSourceChooserOverlay(
    visible: Boolean,
    showBackupImport: Boolean,
    backdrop: LiquidBackdrop?,
    onAddRemote: () -> Unit,
    onAddLocal: () -> Unit,
    onImportBackup: () -> Unit,
    onDismiss: () -> Unit,
) {
    val amColors = AmTheme.colors
    val palette = LocalLiquidGlassPalette.current
    val tokens = remember(amColors.isDark, palette) {
        resolveAmContextMenuSurfaceTokens(isDarkSurface = amColors.isDark, glassPalette = palette)
    }
    val title = stringResource(R.string.server_settings_add_source)
    val commit: (String) -> Unit = { target ->
        when (target) {
            AddSourceTargetRemote -> onAddRemote()
            AddSourceTargetLocal -> onAddLocal()
            AddSourceTargetBackup -> onImportBackup()
        }
    }

    BackHandler(enabled = visible, onBack = onDismiss)

    LiquidMenuOverlayHost(
        visible = visible,
        anchor = remember {
            LiquidMenuAnchor(
                anchorYFraction = 0.24f,
                preferredWidthDp = 304f,
                hideTriggerSource = false,
            )
        },
        onDismiss = onDismiss,
        onCommitTarget = commit,
        backdrop = backdrop,
        isDarkSurface = amColors.isDark,
        panelTestTag = "add_source_chooser_panel",
        scrimTestTag = "add_source_chooser_scrim",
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
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                thickness = 0.5.dp,
                color = tokens.dividerColor,
            )
            AddSourceOptionRow(
                target = AddSourceTargetLocal,
                tag = "add_local_folder_button",
                label = stringResource(R.string.server_settings_add_source_local),
                textColor = tokens.labelPrimary,
                onClick = commit,
            )
            if (showBackupImport) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    thickness = 0.5.dp,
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
            .liquidMenuTarget(target, enabled = true)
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

@Composable
private fun serverBrandTextColor(): Color {
    val m0 = LocalAmM0Colors.current
    val am = AmTheme.colors
    return if (m0.isDark == am.isDark) am.brandText else m0.brandPrimary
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
) {
    companion object {
        fun deleteLibrary(name: String) = ServerConfirmation(
            R.string.server_settings_delete_server_title,
            R.string.server_settings_delete_server_body,
            name,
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
        )

        fun text(
            title: String,
            body: String,
            actionLabel: String,
            cancelLabel: String? = null,
        ) = ServerConfirmation(
            titleRes = 0,
            bodyRes = 0,
            name = "",
            actionRes = 0,
            titleText = title,
            bodyText = body,
            actionText = actionLabel,
            cancelText = cancelLabel,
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
    val menu = rendered
    Box(modifier) {
        val contentSemantics = if (menu != null) Modifier.clearAndSetSemantics {} else Modifier
        Box(Modifier.fillMaxSize().then(contentSemantics)) {
            content(menu != null)
        }
        if (menu != null) {
            ServerDestructiveMenu(
                confirmation = menu,
                visible = confirmation != null,
                isSubmitting = isSubmitting,
                onDismiss = onDismiss,
                onConfirm = onConfirm,
                onCollapseFinished = { if (confirmation == null) rendered = null },
                backdrop = backdrop,
            )
        }
    }
}

private const val ConfirmDeleteTarget = "server_delete_confirm"
private const val CancelDeleteTarget = "server_delete_cancel"

@Composable
private fun ServerDestructiveMenu(
    confirmation: ServerConfirmation,
    visible: Boolean,
    isSubmitting: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onCollapseFinished: () -> Unit,
    backdrop: LiquidBackdrop?,
) {
    val title = confirmation.titleText ?: stringResource(confirmation.titleRes)
    val body = confirmation.bodyText ?: if (confirmation.bodyFormatArgs.isNotEmpty()) {
        stringResource(confirmation.bodyRes, *confirmation.bodyFormatArgs.toTypedArray())
    } else {
        stringResource(confirmation.bodyRes, confirmation.name)
    }
    val cancelLabel = confirmation.cancelText ?: stringResource(R.string.server_settings_cancel)
    val actionLabel = confirmation.actionText ?: stringResource(confirmation.actionRes)
    val amColors = AmTheme.colors
    val isDarkSurface = amColors.isDark || LocalAmM0Colors.current.isDark
    val palette = LocalLiquidGlassPalette.current
    val tokens = remember(isDarkSurface, palette) {
        resolveAmContextMenuSurfaceTokens(isDarkSurface = isDarkSurface, glassPalette = palette)
    }
    val destructiveColor = if (amColors.isDark == isDarkSurface) {
        amColors.destructive
    } else if (isDarkSurface) {
        Color(0xFFFF453A)
    } else {
        Color(0xFFD70015)
    }
    val bodyColor = if (isDarkSurface) tokens.labelSecondary else amColors.labelSecondary
    val actionGuard = remember(confirmation, visible) { ConfirmationActionGuard() }
    var actionCommitted by remember(confirmation, visible) { mutableStateOf(false) }
    val currentVisible by rememberUpdatedState(visible)
    val currentIsSubmitting by rememberUpdatedState(isSubmitting)
    val currentOnConfirm by rememberUpdatedState(onConfirm)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val confirmEnabled = visible && !isSubmitting && !actionCommitted
    val cancelEnabled = visible && !actionCommitted
    val commit: (String) -> Unit = { target ->
        when (target) {
            ConfirmDeleteTarget -> {
                if (actionGuard.tryConfirm(isVisible = currentVisible, isSubmitting = currentIsSubmitting)) {
                    actionCommitted = true
                    currentOnConfirm()
                }
            }
            CancelDeleteTarget -> {
                if (actionGuard.tryDismiss(isVisible = currentVisible)) {
                    actionCommitted = true
                    currentOnDismiss()
                }
            }
        }
    }
    BackHandler(enabled = visible, onBack = { commit(CancelDeleteTarget) })
    LiquidMenuOverlayHost(
        visible = visible,
        anchor = remember { LiquidMenuAnchor(anchorYFraction = 0.38f, preferredWidthDp = 324f, hideTriggerSource = false) },
        onDismiss = { commit(CancelDeleteTarget) },
        onCommitTarget = commit,
        backdrop = backdrop,
        isDarkSurface = isDarkSurface,
        onCollapseFinished = onCollapseFinished,
        panelTestTag = "server_delete_confirmation",
        scrimTestTag = "server_delete_outside",
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)
                .verticalScroll(rememberScrollState())
                .semantics { paneTitle = title }
                .padding(vertical = 8.dp),
        ) {
            Text(
                title,
                style = AmTheme.typography.headline,
                color = tokens.labelPrimary,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp).semantics { heading() },
            )
            Text(
                body,
                style = AmTheme.typography.subhead,
                color = bodyColor,
                modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 12.dp).testTag("server_delete_warning"),
            )
            HorizontalDivider(Modifier.padding(horizontal = 18.dp), thickness = 0.5.dp, color = tokens.dividerColor)
            ServerDeleteMenuItem(
                target = CancelDeleteTarget,
                label = cancelLabel,
                color = if (cancelEnabled) tokens.labelPrimary else tokens.labelPrimary.copy(alpha = 0.42f),
                enabled = cancelEnabled,
                onClick = commit,
            )
            ServerDeleteMenuItem(
                target = ConfirmDeleteTarget,
                label = actionLabel,
                color = if (confirmEnabled) destructiveColor else destructiveColor.copy(alpha = 0.42f),
                enabled = confirmEnabled,
                onClick = commit,
            )
        }
    }
}

@Composable
private fun ServerDeleteMenuItem(target: String, label: String, color: Color, enabled: Boolean, onClick: (String) -> Unit) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 46.dp)
            .testTag(target)
            .liquidMenuTarget(target, enabled = enabled)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = { onClick(target) },
            ).padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(label, style = AmTheme.typography.body, color = color)
    }
}

@Composable
internal fun ServerPageTopBar(
    title: String,
    onBack: () -> Unit,
    backTag: String,
    onAddServer: (() -> Unit)? = null,
    backEnabled: Boolean = true,
) {
    val colors = LocalAmM0Colors.current
    val brandText = serverBrandTextColor()
    Box(Modifier.fillMaxWidth().height(48.dp).background(colors.surfaceCard).padding(horizontal = 16.dp)) {
        Row(
            modifier = Modifier.align(Alignment.CenterStart).height(48.dp).testTag(backTag)
                .clickable(enabled = backEnabled, role = Role.Button, onClick = onBack).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val backTint = if (backEnabled) brandText else colors.labelTertiary
            Image(
                painter = rememberVectorPainter(WeiloMochiIcons.chevronBack()),
                contentDescription = null,
                colorFilter = ColorFilter.tint(backTint),
                modifier = Modifier.size(18.dp),
            )
            Text(
                stringResource(R.string.server_settings_back),
                style = MaterialTheme.typography.titleMedium,
                color = backTint,
            )
        }
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.labelPrimary, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.Center).padding(horizontal = 76.dp))
        if (onAddServer != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .testTag("add_server_button")
                    .clickable(role = Role.Button, onClick = onAddServer)
                    .padding(8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(WeiloMochiIcons.add(), contentDescription = stringResource(R.string.server_settings_add), tint = colors.brandPrimary)
            }
        }
    }
}
