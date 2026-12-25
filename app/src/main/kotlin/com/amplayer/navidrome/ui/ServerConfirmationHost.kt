package com.amplayer.navidrome.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.ui.server.ServerRemovalImpact
import java.util.concurrent.atomic.AtomicBoolean
import ui.feice.mochi.basic.MochiDialogActionRole

/**
 * Thread-safe single-execution guard for dangerous confirmation overlays.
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
    if (visible) {
        RegisterAutomationOverlay(
            overlayId = "servers.confirm_delete",
            occludedTargetPrefix = "servers.",
            onBack = { if (!isSubmitting) onDismiss() },
        )
    }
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
        modifier = Modifier
            .testTag("server_delete_confirmation")
            .automationTarget("servers.confirm_delete.dialog"),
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
