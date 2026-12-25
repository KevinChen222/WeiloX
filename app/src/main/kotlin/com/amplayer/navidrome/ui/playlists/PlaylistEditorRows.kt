package com.amplayer.navidrome.ui.playlists

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiRadioRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.Text

internal fun resolvePlaylistEditorSheetDetents(creating: Boolean): Pair<List<MochiSheetDetent>, MochiSheetDetent> =
    if (creating) {
        listOf(MochiSheetDetent.Large) to MochiSheetDetent.Large
    } else {
        listOf(MochiSheetDetent.Medium, MochiSheetDetent.Large) to MochiSheetDetent.Medium
    }

internal fun resolvePlaylistEditorSheetScrimColor(
    isDark: Boolean,
    lightSurfaceColor: Color,
): Color = if (isDark) Color.Transparent else lightSurfaceColor.copy(alpha = 0.92f)

@Composable
internal fun PlaylistVisibilityOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    WeiloMochiRadioRow(
        selected = selected,
        onClick = { if (!selected) onClick() },
        title = label,
        enabled = enabled,
    )
}

@Composable
internal fun PlaylistEditorStatus(
    busy: Boolean,
    busyLabel: String,
    error: String?,
    offerDeviceFallback: Boolean,
    onDeviceFallback: () -> Unit,
    retryHint: String? = null,
) {
    val colors = AmTheme.colors
    val fallbackLabel = stringResource(R.string.playlist_dialog_save_device_fallback)
    if (busy) {
        Row(
            modifier = Modifier.padding(vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeiloMochiActivityIndicator(size = 18.dp, color = colors.brandPrimary)
            Text(busyLabel, color = colors.labelSecondary, style = AmTheme.typography.body)
        }
    } else if (error != null || offerDeviceFallback) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (error != null) {
                WeiloMochiTipBanner(
                    title = error,
                    message = if (!offerDeviceFallback) retryHint else null,
                    tone = WeiloTipBannerTone.Error,
                    actionLabel = if (offerDeviceFallback) fallbackLabel else null,
                    onAction = if (offerDeviceFallback) onDeviceFallback else null,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            } else if (offerDeviceFallback) {
                WeiloMochiButton(
                    onClick = onDeviceFallback,
                    style = MochiButtonStyle.Tonal,
                    yieldToScroll = true,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = fallbackLabel,
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.brandText,
                    )
                }
            }
        }
    }
}
