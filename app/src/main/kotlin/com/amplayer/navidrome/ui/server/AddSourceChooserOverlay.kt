package com.amplayer.navidrome.ui.server

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuSurfaceTokens
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.asRawBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.backdropEpoch
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import ui.feice.mochi.basic.MochiAlign
import ui.feice.mochi.basic.MochiAnchoredMenuController
import ui.feice.mochi.basic.MochiAnchoredMenuOverlay
import ui.feice.mochi.basic.MochiOpenMode
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.mochiMenuTarget
import ui.feice.mochi.effect.glass.mochiBackdropFromRaw

private const val AddSourceTargetRemote = "add_source_remote"
private const val AddSourceTargetLocal = "add_source_local"
private const val AddSourceTargetPluginFile = "add_source_plugin_file"
private const val AddSourceTargetPluginUrl = "add_source_plugin_url"
private const val AddSourceTargetBackup = "add_source_backup"

@Composable
internal fun AddSourceChooserOverlay(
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
