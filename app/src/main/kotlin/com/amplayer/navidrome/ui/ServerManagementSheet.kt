package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuSurfaceTokens
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuAnchor
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuOverlayHost
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTarget
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.kyant.capsule.ContinuousRoundedRectangle
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.collections.immutable.ImmutableList

@Immutable
data class PendingTofuCertificate(
    val draft: ServerDraft,
    val sha256Fingerprint: String,
    val subject: String,
    val issuer: String,
    val testOnly: Boolean = false,
    val musicFolder: ServerMusicFolderSelection? = null,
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
)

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
    onLoadMusicFolders: (ServerId) -> Unit = {},
) {
    var showAddServer by rememberSaveable { mutableStateOf(false) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var resetId by rememberSaveable { mutableStateOf<String?>(null) }
    val editing = servers.firstOrNull { it.id.value == editId }
    val deleting = servers.firstOrNull { it.id.value == deleteId }
    val resetting = servers.firstOrNull { it.id.value == resetId && it.isLocalFolder }
    val remoteEditId = editing?.takeUnless { it.isLocalFolder }?.id
    LaunchedEffect(remoteEditId) {
        remoteEditId?.let(onLoadMusicFolders)
    }
    val goBack: () -> Unit = {
        if (!formState.isSubmitting) {
            onClearForm()
            if (showAddServer || editId != null) {
                showAddServer = false
                editId = null
            } else {
                onBack()
            }
        }
    }
    BackHandler(enabled = deleting == null && resetting == null, onBack = goBack)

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

    if (showAddServer || editing?.isLocalFolder == false) {
        key(editing?.id) {
            AddServerScreen(
                formState = formState,
                onBack = goBack,
                onSubmitDraft = onSubmitDraft,
                onConfirmTofuCert = onConfirmTofuCert,
                onDismissTofuCert = onDismissTofuCert,
                modifier = modifier,
                server = editing,
                onTestDraft = onTestDraft,
                onInputChanged = onClearForm,
                onDelete = {
                    editing?.let { onDeleteServer(it.id) }
                    editId = null
                },
            )
        }
        return
    }

    val colors = LocalAmM0Colors.current
    val brandText = serverBrandTextColor()
    val backdrop = rememberLiquidBackdrop()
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
        Column(
            modifier = Modifier.fillMaxSize().liquidGlassSource(backdrop, enabled = confirmationVisible)
                .background(colors.bgGrouped).statusBarsPadding().navigationBarsPadding(),
        ) {
            ServerPageTopBar(
                title = stringResource(if (editing == null) R.string.server_settings_title else R.string.server_settings_local_edit),
                onBack = goBack,
                backTag = "server_back_button",
                backEnabled = !formState.isSubmitting,
                onAddServer = if (editing == null && !formState.isSubmitting) {
                    { onClearForm(); showAddServer = true }
                } else null,
            )
            HorizontalDivider(thickness = 0.5.dp, color = colors.separatorHairline)
            if (editing != null) {
                Column(
                    modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(editing.name, style = MaterialTheme.typography.titleLarge, color = colors.labelPrimary)
                    Text(LocalFolderLibraryManager.formatFolderSubtitle(editing.primaryUrl), color = colors.labelSecondary)
                    LocalLibraryActions(
                        enabled = !formState.isSubmitting,
                        onAppend = { pickFolder(editing.id, append = true) },
                        onReset = { resetId = editing.id.value },
                        onRescan = { onRescanLocalFolder(editing) },
                    )
                    DeleteLibraryButton("server_edit_delete_button", !formState.isSubmitting) { deleteId = editing.id.value }
                    formState.errorMessage?.let { ServerFormError(it) }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f).testTag("server_management_list"),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (servers.isNotEmpty()) {
                        item(key = "saved_servers_header") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(stringResource(R.string.server_settings_saved, servers.size),
                                    style = MaterialTheme.typography.titleLarge, color = colors.labelPrimary)
                                Text(stringResource(R.string.server_settings_gesture_hint),
                                    style = MaterialTheme.typography.bodySmall, color = colors.labelSecondary)
                            }
                        }
                    }
                    items(servers, key = { it.id.value }) { server ->
                        ServerLibraryCard(
                            server = server,
                            active = server.id == activeServerId,
                            enabled = !formState.isSubmitting,
                            onSelect = { onSelectServer(server.id) },
                            onEdit = { onClearForm(); editId = server.id.value },
                            onDelete = { deleteId = server.id.value },
                            localActions = if (server.isLocalFolder) {
                                {
                                    LocalLibraryActions(
                                        enabled = !formState.isSubmitting,
                                        onAppend = { pickFolder(server.id, append = true) },
                                        onReset = { resetId = server.id.value },
                                        onRescan = { onRescanLocalFolder(server) },
                                    )
                                }
                            } else null,
                        )
                    }
                    item(key = "local_music_folder_card") {
                        Column(
                            modifier = Modifier.fillMaxWidth().clip(ServerCardShape).background(colors.surfaceCard)
                                .border(0.5.dp, colors.cardBorder, ServerCardShape).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(stringResource(R.string.server_settings_local_title), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.server_settings_local_description), color = colors.labelSecondary)
                            TextButton(
                                onClick = { pickFolder() },
                                enabled = !formState.isSubmitting,
                                modifier = Modifier.testTag("add_local_folder_button"),
                            ) {
                                Text(
                                    stringResource(R.string.server_settings_local_new),
                                    color = if (!formState.isSubmitting) brandText else colors.labelTertiary,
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
}

private val ServerCardShape = ContinuousRoundedRectangle(16.dp)

@Composable
private fun ServerLibraryCard(
    server: ServerConfig,
    active: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    localActions: (@Composable () -> Unit)?,
) {
    val colors = LocalAmM0Colors.current
    val brandText = serverBrandTextColor()
    Column(
        modifier = Modifier.fillMaxWidth().clip(ServerCardShape).background(colors.surfaceCard)
            .border(if (active) 1.dp else 0.5.dp, if (active) colors.brandPrimary else colors.cardBorder, ServerCardShape)
            .padding(end = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier.weight(1f).testTag("server_row_${server.id.value}")
                    .combinedClickable(
                        enabled = enabled,
                        role = Role.Button,
                        onClickLabel = stringResource(R.string.server_settings_switch),
                        onLongClickLabel = stringResource(
                            if (server.isLocalFolder) R.string.server_settings_local_edit else R.string.server_settings_edit,
                        ),
                        onClick = onSelect,
                        onLongClick = onEdit,
                    ).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).background(if (active) colors.brandPrimary else colors.labelTertiary, CircleShape))
                    Text(server.name, style = MaterialTheme.typography.titleMedium, color = colors.labelPrimary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (server.isLocalFolder) {
                        Text(stringResource(R.string.server_settings_local), style = MaterialTheme.typography.labelSmall)
                    }
                    if (active) {
                        Text(stringResource(R.string.server_settings_active), style = MaterialTheme.typography.labelSmall,
                            color = brandText)
                    }
                }
                Text(
                    text = if (server.isLocalFolder) LocalFolderLibraryManager.formatFolderSubtitle(server.primaryUrl)
                    else "${server.username} @ ${server.primaryUrl}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val capabilities = server.capabilities
                val capabilitySummary = buildList {
                    if (capabilities.isOpenSubsonic) add("OpenSubsonic")
                    capabilities.serverType?.let { add(it) }
                    if (capabilities.supportsFormPost) add("formPost")
                    if (capabilities.supportsTranscodeOffset) add("transcodeOffset")
                    if (capabilities.supportsSongLyrics) add("songLyrics")
                    if (server.hasPinnedCertificate) add("TOFU TLS")
                }.joinToString(" · ")
                if (capabilitySummary.isNotEmpty()) {
                    Text(capabilitySummary, style = MaterialTheme.typography.labelMedium, color = brandText)
                }
            }
            DeleteLibraryButton("server_delete_${server.id.value}", enabled, onDelete)
        }
        localActions?.invoke()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalLibraryActions(enabled: Boolean, onAppend: () -> Unit, onReset: () -> Unit, onRescan: () -> Unit) {
    val colors = LocalAmM0Colors.current
    val brandText = serverBrandTextColor()
    val actionTextColor = if (enabled) brandText else colors.labelTertiary
    val destructiveTextColor = if (enabled) serverDestructiveColor() else colors.labelTertiary
    FlowRow(Modifier.padding(horizontal = 8.dp)) {
        TextButton(onClick = onAppend, enabled = enabled) {
            Text(stringResource(R.string.server_settings_local_append), color = actionTextColor)
        }
        TextButton(onClick = onRescan, enabled = enabled) {
            Text(stringResource(R.string.server_settings_local_rescan), color = actionTextColor)
        }
        TextButton(onClick = onReset, enabled = enabled) {
            Text(stringResource(R.string.server_settings_local_reset), color = destructiveTextColor)
        }
    }
}

@Composable
private fun DeleteLibraryButton(tag: String, enabled: Boolean, onDelete: () -> Unit) {
    val color = if (enabled) serverDestructiveColor() else LocalAmM0Colors.current.labelTertiary
    TextButton(onClick = onDelete, enabled = enabled, modifier = Modifier.testTag(tag)) {
        Text(stringResource(R.string.server_settings_delete), color = color)
    }
}

@Composable
private fun serverBrandTextColor(): Color {
    val m0 = LocalAmM0Colors.current
    val am = AmTheme.colors
    return if (m0.isDark == am.isDark) am.brandText else m0.brandPrimary
}

@Composable
private fun serverDestructiveColor(): Color {
    val m0 = LocalAmM0Colors.current
    val am = AmTheme.colors
    return if (m0.isDark == am.isDark) am.destructive else if (m0.isDark) Color(0xFFFF453A) else Color(0xFFD70015)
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
) {
    companion object {
        fun deleteLibrary(name: String) = ServerConfirmation(
            R.string.server_settings_delete_server_title,
            R.string.server_settings_delete_server_body,
            name,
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
    val body = confirmation.bodyText ?: stringResource(confirmation.bodyRes, confirmation.name)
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
            modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp)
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
        Box(
            modifier = Modifier.align(Alignment.CenterStart).height(48.dp).testTag(backTag)
                .clickable(enabled = backEnabled, role = Role.Button, onClick = onBack).padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(R.string.server_settings_back),
                style = MaterialTheme.typography.titleMedium,
                color = if (backEnabled) brandText else colors.labelTertiary,
            )
        }
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.labelPrimary, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.Center).padding(horizontal = 76.dp))
        if (onAddServer != null) {
            IconButton(onClick = onAddServer, modifier = Modifier.align(Alignment.CenterEnd).testTag("add_server_button")) {
                Icon(AmIcons.Plus, contentDescription = stringResource(R.string.server_settings_add), tint = colors.brandPrimary)
            }
        }
    }
}
