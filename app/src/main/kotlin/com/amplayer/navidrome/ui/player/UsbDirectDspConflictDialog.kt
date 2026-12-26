package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.playback.usb.UsbExclusiveOutputBridge
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme

/**
 * Quick USB Exclusive control callbacks surfaced in [SignalPathDsdCard] via [LocalSignalPathUsbActions]
 * without inflating [NowPlayingMediaInfoDialog]'s parameter count.
 */
@Immutable
internal data class SignalPathUsbActions(
    val onRetryUsb: (() -> Unit)? = null,
    val onCycleDsdMode: ((DsdOutputMode) -> Unit)? = null,
    val onReleaseUsb: (() -> Unit)? = null,
)

internal val LocalSignalPathUsbActions: ProvidableCompositionLocal<SignalPathUsbActions> =
    staticCompositionLocalOf { SignalPathUsbActions() }

/**
 * Intercepts attempts to enable EQ/DSP while direct Native DSD or DoP is active, prompting
 * the user to either switch DSD output to PCM (applying the requested DSP settings) or cancel.
 */
@Composable
internal fun rememberDirectDsdConflictGuardedDspUpdater(
    currentDsp: DspSettings,
    onUpdateDspSettings: (DspSettings) -> Unit,
    onSwitchDsdToPcm: (() -> Unit)? = null,
    isDirectDsdOrDopActive: Boolean = UsbExclusiveOutputBridge.isDirectDsdOrDopActive,
): (DspSettings) -> Unit {
    var pendingDsp by remember { mutableStateOf<DspSettings?>(null) }
    val colors = AmTheme.colors

    WeiloMochiDialog(
        visible = pendingDsp != null,
        title = stringResource(R.string.usb_dsp_conflict_title),
        onDismissRequest = { pendingDsp = null },
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.usb_dac_cancel_action),
                role = MochiDialogActionRole.Cancel,
            ) {
                pendingDsp = null
            },
            weiloDialogAction(
                label = stringResource(R.string.usb_dsp_conflict_switch_pcm),
                role = MochiDialogActionRole.Default,
            ) {
                val requested = pendingDsp
                pendingDsp = null
                if (requested != null) {
                    onSwitchDsdToPcm?.invoke()
                    onUpdateDspSettings(requested)
                }
            },
        ),
    ) {
        Text(
            text = stringResource(R.string.usb_dsp_conflict_body),
            style = MochiTheme.textStyles.footnote,
            color = colors.labelSecondary,
        )
    }

    return { nextDsp ->
        val enablingDsp = !currentDsp.hasActiveProcessing && nextDsp.hasActiveProcessing
        if (enablingDsp && isDirectDsdOrDopActive && onSwitchDsdToPcm != null) {
            pendingDsp = nextDsp
        } else {
            onUpdateDspSettings(nextDsp)
        }
    }
}
