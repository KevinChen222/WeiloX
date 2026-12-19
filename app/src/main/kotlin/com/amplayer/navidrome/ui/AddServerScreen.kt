package com.amplayer.navidrome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiRadioRow
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.server.ServerEndpointDraft
import com.amplayer.navidrome.ui.server.ServerEndpointDraftLogic
import com.amplayer.navidrome.ui.server.ServerEndpointsEditorSection
import com.amplayer.navidrome.ui.server.ServerStatusAndRoutingCard
import com.amplayer.navidrome.ui.settings.SettingsSubPageFloatingHeader
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.computeSettingsSubPageTopClearance
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiRoundedRectangle

@Composable
internal fun AddServerScreen(
    formState: ServerFormUiState,
    onBack: () -> Unit,
    onSubmitDraft: (ServerDraft, ServerMusicFolderSelection?) -> Unit,
    onConfirmTofuCert: () -> Unit,
    onDismissTofuCert: () -> Unit,
    modifier: Modifier = Modifier,
    server: ServerConfig? = null,
    onTestDraft: (ServerDraft) -> Unit = {},
    onInputChanged: () -> Unit = {},
    onDelete: () -> Unit = {},
    // Stage 2 multi-route & multi-server additions (all with safe defaults)
    existingServerCount: Int = 0,
    runtimeState: ServerRouteRuntimeState? = null,
    isServerProbing: Boolean = false,
    onSubmitDraftWithActivation: ((ServerDraft, ServerMusicFolderSelection?, Boolean) -> Unit)? = null,
    onUpdateRouteSelection: (ServerId, EndpointRouteMode, String?) -> Unit = { _, _, _ -> },
    onProbeServerEndpoints: (ServerId, String?) -> Unit = { _, _ -> },
    onProbeDraftEndpoints: (ServerDraft, String?) -> Unit = { _, _ -> },
    onPromptEndpointTofu: (ServerDraft, String, String, EndpointHealthSnapshot, ServerId?) -> Unit = { _, _, _, _, _ -> },
    onRequestServerRemoval: ((ServerId) -> Unit)? = null,
    onSetBackgroundCatalogSyncEnabled: (ServerId, Boolean) -> Unit = { _, _ -> },
) {
    val colors = AmTheme.colors
    val focus = LocalFocusManager.current
    val backdrop = rememberLiquidBackdrop()
    val topBarBackdrop = rememberLiquidBackdrop()
    val dialogBackdropTracker = rememberModalBackdropDemandTracker()
    val isNavTransitioning = LocalIsNavTransitioning.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topContentClearance = computeSettingsSubPageTopClearance(statusBarTop)
    val busy = formState.isSubmitting
    val enabled = ServerFormContract.isFormEnabled(formState)
    val errorVisibility = rememberServerFormErrorVisibility(formState.errorMessage, busy)
    val displayedError = errorVisibility.displayedError(formState.errorMessage)
    val notifyConnectionInputEdited = {
        errorVisibility.dismiss()
        onInputChanged()
    }

    val serverKey = server?.id?.value
    val initialEndpoints = remember(serverKey) { ServerEndpointDraftLogic.initialDraftsFor(server) }
    var name by rememberSaveable(serverKey) { mutableStateOf(server?.name ?: "Home Navidrome") }
    var endpoints by remember(serverKey) { mutableStateOf(initialEndpoints) }
    var expandedEndpointIds by remember(serverKey) {
        mutableStateOf(
            if (initialEndpoints.size <= 1) {
                initialEndpoints.firstOrNull()?.let { setOf(it.id) }.orEmpty()
            } else {
                emptySet()
            },
        )
    }
    var routeMode by rememberSaveable(serverKey) { mutableStateOf(server?.routeMode ?: EndpointRouteMode.AUTO) }
    var preferredEndpointId by rememberSaveable(serverKey) { mutableStateOf(server?.preferredEndpointId) }
    var username by rememberSaveable(serverKey) { mutableStateOf(server?.username.orEmpty()) }
    var secret by remember(serverKey) { mutableStateOf("") }
    var authMode by rememberSaveable(serverKey) { mutableStateOf(server?.authMode ?: AuthMode.SUBSONIC_TOKEN_SALT) }
    var folderId by rememberSaveable(serverKey) { mutableStateOf(server?.musicFolderId) }
    var backgroundCatalogSyncEnabled by rememberSaveable(serverKey) {
        mutableStateOf(server?.backgroundCatalogSyncEnabled ?: true)
    }
    var showMinEnabledHint by remember(serverKey) { mutableStateOf(false) }
    var pendingEndpointRemoval by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingServerRemoval by rememberSaveable { mutableStateOf(false) }

    // Keep pinned endpoints synced when a saved server's per-endpoint TOFU pin is updated externally.
    LaunchedEffect(server?.backgroundCatalogSyncEnabled) {
        if (server != null) {
            backgroundCatalogSyncEnabled = server.backgroundCatalogSyncEnabled
        }
    }
    LaunchedEffect(server?.endpoints, server?.routeMode, server?.preferredEndpointId) {
        if (server != null) {
            val savedById = server.resolvedEndpoints().associateBy { it.id }
            endpoints = endpoints.map { localEp ->
                val savedEp = savedById[localEp.id]
                if (savedEp != null && savedEp.hasPinnedCertificate && !localEp.hasPinnedCertificate) {
                    localEp.copy(
                        tlsMode = savedEp.tlsMode,
                        pinnedCertSha256 = savedEp.pinnedCertSha256,
                    )
                } else {
                    localEp
                }
            }
        }
    }

    // Apply accepted draft TOFU pin cleanly to the targeted draft endpoint.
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

    val canKeepCredential = server != null && authMode == server.authMode
    val canSubmit = enabled && ServerEndpointDraftLogic.hasValidEndpoints(endpoints)
    val isAddingSecondaryServer = server == null && existingServerCount > 0
    val mergedHealth = remember(runtimeState?.endpointHealth, formState.draftEndpointHealth) {
        (runtimeState?.endpointHealth.orEmpty()) + formState.draftEndpointHealth
    }
    val activeEndpointId = runtimeState?.activeEndpointId
        ?: runtimeState?.lastSucceededEndpointId
        ?: runtimeState?.selectedEndpointId
    val isProbingAny = isServerProbing || formState.isProbingEndpoints

    fun buildCurrentDraft(
        overrideMode: EndpointRouteMode = routeMode,
        overridePreferredId: String? = preferredEndpointId,
    ): ServerDraft = ServerEndpointDraftLogic.buildServerDraft(
        existingServer = server,
        name = name,
        endpoints = endpoints,
        routeMode = overrideMode,
        preferredEndpointId = overridePreferredId,
        username = username,
        secret = secret,
        authMode = authMode,
        acceptedTestPin = formState.acceptedTestPin,
        acceptedTestPinEndpointId = formState.acceptedTestPinEndpointId,
        backgroundCatalogSyncEnabled = backgroundCatalogSyncEnabled,
    )

    fun hasUnsavedRouteOrCredEdits(): Boolean {
        val existing = server ?: return true
        return buildCurrentDraft().changesConnectionFrom(existing) ||
            endpoints.map { it.id to it.enabled } != existing.resolvedEndpoints().map { it.id to it.enabled } ||
            endpoints.map { it.label.trim() to it.networkScope } !=
            existing.resolvedEndpoints().map { it.label.trim() to it.networkScope }
    }

    fun submit(activateImmediately: Boolean) {
        focus.clearFocus()
        errorVisibility.resetForSubmission()
        val draft = buildCurrentDraft()
        val selection = server?.takeIf { it.musicFolderId != folderId }
            ?.let { ServerMusicFolderSelection(folderId) }
        if (onSubmitDraftWithActivation != null) {
            onSubmitDraftWithActivation(draft, selection, activateImmediately)
        } else {
            onSubmitDraft(draft, selection)
        }
    }

    fun handleRouteModeChange(nextMode: EndpointRouteMode) {
        val resolvedPreferred = ServerEndpointDraftLogic.resolvePreferredEndpointId(
            endpoints = endpoints,
            mode = nextMode,
            currentPreferredId = preferredEndpointId,
        )
        routeMode = nextMode
        preferredEndpointId = resolvedPreferred
        if (server != null && !hasUnsavedRouteOrCredEdits()) {
            onUpdateRouteSelection(server.id, nextMode, resolvedPreferred)
        }
    }

    fun handleSelectPreferred(endpointId: String) {
        preferredEndpointId = endpointId
        if (server != null && !hasUnsavedRouteOrCredEdits()) {
            onUpdateRouteSelection(server.id, routeMode, endpointId)
        }
    }

    fun handleProbe(targetEndpointId: String?) {
        focus.clearFocus()
        if (server != null && !hasUnsavedRouteOrCredEdits()) {
            onProbeServerEndpoints(server.id, targetEndpointId)
        } else {
            onProbeDraftEndpoints(buildCurrentDraft(), targetEndpointId)
        }
    }

    CompositionLocalProvider(
        LocalLiquidBackdrop provides backdrop,
        LocalModalBackdropDemandTracker provides dialogBackdropTracker,
    ) {
        ProvideWeiloMochiBackdrop(backdrop) {
            ServerTofuConfirmDialog(
                pending = formState.pendingTofuCert,
                onConfirm = onConfirmTofuCert,
                onDismiss = onDismissTofuCert,
            )
            ServerConfirmationHost(
                modifier = modifier.fillMaxSize(),
                confirmation = when {
                    pendingServerRemoval && server != null -> ServerConfirmation.deleteLibrary(server.name)
                    pendingEndpointRemoval != null -> pendingEndpointRemoval?.let { index ->
                        endpoints.getOrNull(index)?.let { ep ->
                            ServerConfirmation(
                                R.string.server_settings_delete_fallback_title,
                                R.string.server_settings_delete_fallback_body,
                                ep.effectiveLabel.ifBlank { stringResource(R.string.server_settings_fallback, index + 1) },
                            )
                        }
                    }
                    else -> null
                },
                backdrop = backdrop,
                isSubmitting = busy,
                onDismiss = {
                    pendingServerRemoval = false
                    pendingEndpointRemoval = null
                },
                onConfirm = {
                    if (pendingServerRemoval) {
                        pendingServerRemoval = false
                        onDelete()
                    } else {
                        pendingEndpointRemoval?.let { index ->
                            if (ServerEndpointDraftLogic.canDelete(endpoints, index)) {
                                val removedId = endpoints[index].id
                                val remaining = endpoints.filterIndexed { i, _ -> i != index }
                                endpoints = remaining
                                expandedEndpointIds = expandedEndpointIds - removedId
                                preferredEndpointId = ServerEndpointDraftLogic.resolvePreferredEndpointId(
                                    endpoints = remaining,
                                    mode = routeMode,
                                    currentPreferredId = preferredEndpointId,
                                )
                                showMinEnabledHint = false
                                notifyConnectionInputEdited()
                            }
                        }
                        pendingEndpointRemoval = null
                    }
                },
            ) { confirmationVisible ->
                val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .liquidGlassSource(backdrop, enabled = confirmationVisible || dialogBackdropTracker.isActive)
                        .background(colors.bgGroupedPrimary)
                        .testTag("add_server_screen"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .liquidGlassSource(
                                backdrop = topBarBackdrop,
                                enabled = true,
                                freezeRecording = {
                                    isNavTransitioning || confirmationVisible || dialogBackdropTracker.isActive
                                },
                                maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                            )
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .testTag("add_server_form_scroll")
                    .padding(
                        start = SettingsSubPageMetrics.HorizontalPadding,
                        end = SettingsSubPageMetrics.HorizontalPadding,
                        top = topContentClearance,
                        bottom = navBottom + SettingsSubPageMetrics.BottomClearanceExtra,
                    ),
                verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
            ) {
                // 1. Top Status & Routing Panel (editing existing server)
                if (server != null) {
                    ServerStatusAndRoutingCard(
                        server = server,
                        endpoints = endpoints,
                        routeMode = routeMode,
                        runtimeState = runtimeState,
                        isProbing = isProbingAny,
                        enabled = enabled,
                        onRouteModeChange = ::handleRouteModeChange,
                        onProbeAll = { handleProbe(null) },
                    )
                }

                // 2. Server alias
                ServerIdentityFormCard(
                    name = name,
                    onNameChange = { name = it },
                    enabled = enabled,
                    onAnyInputEdited = { errorVisibility.dismiss() },
                )

                // 3. Multi-endpoint connection routes block (shared with OnboardingServerScreen)
                ServerEndpointsEditorSection(
                    endpoints = endpoints,
                    expandedEndpointIds = expandedEndpointIds,
                    routeMode = routeMode,
                    preferredEndpointId = preferredEndpointId,
                    activeEndpointId = activeEndpointId,
                    endpointHealth = mergedHealth,
                    enabled = enabled,
                    isProbing = isProbingAny,
                    showMinEnabledHint = showMinEnabledHint,
                    showRouteModePicker = server == null,
                    onToggleExpanded = { epId ->
                        expandedEndpointIds = if (epId in expandedEndpointIds) {
                            expandedEndpointIds - epId
                        } else {
                            expandedEndpointIds + epId
                        }
                    },
                    onUpdateEndpoint = { idx, updated ->
                        val previous = endpoints.getOrNull(idx)
                        endpoints = endpoints.toMutableList().apply { set(idx, updated) }
                        showMinEnabledHint = false
                        val connectivityChanged = previous == null ||
                            previous.url != updated.url ||
                            previous.allowInsecureHttp != updated.allowInsecureHttp ||
                            previous.tlsMode != updated.tlsMode ||
                            previous.pinnedCertSha256 != updated.pinnedCertSha256
                        if (connectivityChanged) {
                            notifyConnectionInputEdited()
                        } else {
                            errorVisibility.dismiss()
                        }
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
                            notifyConnectionInputEdited()
                        }
                    },
                    onMoveEndpoint = { from, to ->
                        endpoints = ServerEndpointDraftLogic.move(endpoints, from, to)
                        errorVisibility.dismiss()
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
                            focus.clearFocus()
                            val target = endpoints[idx]
                            if (target.url.isBlank()) {
                                val remaining = endpoints.filterIndexed { i, _ -> i != idx }
                                endpoints = remaining
                                expandedEndpointIds = expandedEndpointIds - target.id
                            } else {
                                pendingEndpointRemoval = idx
                            }
                        }
                    },
                    onSelectPreferredEndpoint = ::handleSelectPreferred,
                    onRouteModeChange = ::handleRouteModeChange,
                    onProbeEndpoint = { epId -> handleProbe(epId) },
                    onProbeAllEndpoints = if (server == null) ({ handleProbe(null) }) else null,
                    onTrustUntrustedCert = { ep, snap ->
                        val savedTargetId = server?.id?.takeIf { !hasUnsavedRouteOrCredEdits() }
                        onPromptEndpointTofu(
                            buildCurrentDraft(),
                            ep.id,
                            ep.effectiveLabel,
                            snap,
                            savedTargetId,
                        )
                    },
                )

                // 4. Account & Authentication section
                ServerAccountFormCard(
                    username = username,
                    onUsernameChange = {
                        username = it
                        notifyConnectionInputEdited()
                    },
                    authMode = authMode,
                    onAuthModeChange = {
                        authMode = it
                        notifyConnectionInputEdited()
                    },
                    secret = secret,
                    onSecretChange = {
                        secret = it
                        notifyConnectionInputEdited()
                    },
                    enabled = enabled,
                    keepCredentialHint = if (canKeepCredential) {
                        stringResource(R.string.server_settings_keep_credential)
                    } else {
                        null
                    },
                    onAnyInputEdited = { errorVisibility.dismiss() },
                )

                // 4b. Background catalog sync preference (online servers)
                WeiloMochiListCard(animateHeight = false) {
                    SettingsToggleRow(
                        title = stringResource(R.string.settings_background_catalog_sync_title),
                        subtitle = stringResource(R.string.settings_background_catalog_sync_subtitle),
                        checked = backgroundCatalogSyncEnabled,
                        enabled = enabled,
                        testTag = "server_background_catalog_sync_switch",
                        onCheckedChange = { next ->
                            backgroundCatalogSyncEnabled = next
                            if (server != null && !hasUnsavedRouteOrCredEdits()) {
                                onSetBackgroundCatalogSyncEnabled(server.id, next)
                            }
                        },
                    )
                }

                // 5. Music Folder section (existing server only)
                if (server != null) {
                    ServerFormCard {
                        Text(
                            text = stringResource(R.string.server_settings_folder),
                            style = AmTheme.typography.headline,
                            color = colors.labelPrimary,
                        )
                        Column(Modifier.selectableGroup()) {
                            FolderOption(
                                name = stringResource(R.string.server_settings_folder_all),
                                selected = folderId == null,
                                enabled = enabled,
                                tag = "server_music_folder_all",
                            ) { folderId = null }
                            val folders = formState.musicFolders.orEmpty()
                            folders.forEach { folder ->
                                FolderOption(
                                    name = folder.name,
                                    selected = folderId == folder.id,
                                    enabled = enabled,
                                    tag = "server_music_folder_${folder.id}",
                                ) { folderId = folder.id }
                            }
                            val selectedId = folderId
                            if (selectedId != null && folders.none { it.id == selectedId }) {
                                FolderOption(selectedId, true, enabled, "server_music_folder_current") {}
                            }
                        }
                        if (formState.musicFolders == null) {
                            val hint = when {
                                buildCurrentDraft().changesConnectionFrom(server) -> R.string.server_settings_folder_save_hint
                                formState.connectionTestPassed -> R.string.server_settings_folder_unavailable
                                else -> R.string.server_settings_folder_test_hint
                            }
                            Text(
                                text = stringResource(hint),
                                style = AmTheme.typography.caption1,
                                color = colors.labelSecondary,
                            )
                        }
                    }
                }

                // 6. Test & Save Actions card
                ServerFormCard {
                    displayedError?.let { ServerFormError(it) }

                    if (formState.connectionTestPassed) {
                        Text(
                            text = stringResource(R.string.server_settings_test_success),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                            color = colors.brandText,
                            modifier = Modifier.testTag("server_test_success"),
                        )
                    }

                    if (busy) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            WeiloMochiActivityIndicator(
                                size = 16.dp,
                                color = colors.brandPrimary,
                            )
                            Text(
                                text = stringResource(R.string.server_settings_working),
                                style = AmTheme.typography.subhead,
                                color = colors.labelSecondary,
                            )
                        }
                    }

                    WeiloMochiButton(
                        onClick = {
                            focus.clearFocus()
                            errorVisibility.resetForSubmission()
                            onTestDraft(buildCurrentDraft())
                        },
                        enabled = canSubmit,
                        style = MochiButtonStyle.Text,
                        yieldToScroll = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_test_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.server_settings_test),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = if (canSubmit) colors.brandText else colors.labelSecondary,
                        )
                    }

                    if (isAddingSecondaryServer) {
                        // Adding 2nd+ server: side-by-side "Save" (no switch) and "Save & Switch"
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            WeiloMochiButton(
                                onClick = { submit(activateImmediately = false) },
                                enabled = canSubmit,
                                style = MochiButtonStyle.Outlined,
                                yieldToScroll = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag(ServerFormContract.TAG_SAVE_ONLY_BUTTON),
                            ) {
                                Text(
                                    text = stringResource(R.string.server_settings_save_only),
                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (canSubmit) colors.labelPrimary else colors.labelTertiary,
                                )
                            }
                            WeiloMochiButton(
                                onClick = { submit(activateImmediately = true) },
                                enabled = canSubmit,
                                style = MochiButtonStyle.Filled,
                                yieldToScroll = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag(ServerFormContract.TAG_SAVE_BUTTON),
                            ) {
                                Text(
                                    text = stringResource(R.string.server_settings_save_and_switch),
                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (canSubmit) colors.onBrandPrimary else colors.brandText.copy(alpha = 0.65f),
                                )
                            }
                        }
                    } else {
                        WeiloMochiButton(
                            onClick = { submit(activateImmediately = server == null) },
                            enabled = canSubmit,
                            style = MochiButtonStyle.Filled,
                            yieldToScroll = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(ServerFormContract.TAG_SAVE_BUTTON),
                        ) {
                            Text(
                                text = stringResource(
                                    if (server == null) R.string.server_settings_save
                                    else R.string.server_settings_save_changes,
                                ),
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                color = if (canSubmit) colors.onBrandPrimary else colors.brandText.copy(alpha = 0.65f),
                            )
                        }
                    }
                }

                // 7. Bottom Safe Danger Zone (existing server only)
                if (server != null) {
                    val dangerShape = remember { MochiRoundedRectangle(26.dp) }
                    WeiloMochiListCard(
                        showDividers = false,
                        animateHeight = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(0.75.dp, colors.destructive.copy(alpha = 0.28f), dangerShape),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.server_settings_danger_zone_title),
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.destructive,
                            )
                            Text(
                                text = stringResource(R.string.server_settings_danger_zone_desc),
                                style = AmTheme.typography.caption1,
                                color = colors.labelSecondary,
                            )
                            WeiloMochiButton(
                                onClick = {
                                    focus.clearFocus()
                                    if (onRequestServerRemoval != null) {
                                        onRequestServerRemoval(server.id)
                                    } else {
                                        pendingServerRemoval = true
                                    }
                                },
                                enabled = enabled,
                                style = MochiButtonStyle.Text,
                                destructive = true,
                                yieldToScroll = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("server_edit_delete_button"),
                            ) {
                                Text(
                                    text = stringResource(R.string.server_settings_remove_server),
                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (enabled) colors.destructive else colors.destructive.copy(alpha = 0.45f),
                                )
                            }
                        }
                    }
                }
            }

            SettingsSubPageFloatingHeader(
                title = stringResource(if (server == null) R.string.server_settings_add else R.string.server_settings_edit),
                onBack = { focus.clearFocus(); onBack() },
                backTestTag = "add_server_back_button",
                backEnabled = !busy,
                topBarBackdrop = topBarBackdrop,
                canSampleBackdrop = { !isNavTransitioning && !confirmationVisible && !dialogBackdropTracker.isActive },
            )
        }
    }
        }
    }
}

@Composable
private fun FolderOption(name: String, selected: Boolean, enabled: Boolean, tag: String, onSelect: () -> Unit) {
    WeiloMochiRadioRow(
        selected = selected,
        onClick = onSelect,
        title = name,
        enabled = enabled,
        modifier = Modifier.testTag(tag),
    )
}
