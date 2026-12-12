package com.amplayer.navidrome.ui.settings

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import ui.feice.mochi.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.ui.AvatarOperation
import com.amplayer.navidrome.ui.UiSettingsViewModel
import ui.feice.mochi.basic.MochiButtonStyle

@Composable
fun CustomAvatarSettingsSection(viewModel: UiSettingsViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val path by viewModel.customAvatarPath.collectAsStateWithLifecycle()
    val operation by viewModel.customAvatarOperation.collectAsStateWithLifecycle()
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var pickerError by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        pickerOpen = false
        if (uri != null) viewModel.importCustomAvatar(uri)
    }
    val enabled = !pickerOpen && operation.busy == null
    val colors = AmTheme.colors
    WeiloMochiListSection(
        header = stringResource(R.string.settings_avatar_section_header),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val isImporting = operation.busy == AvatarOperation.IMPORT
                WeiloMochiButton(
                    onClick = {
                        if (!pickerOpen) {
                            pickerError = null
                            pickerOpen = true
                            try {
                                picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                            } catch (_: ActivityNotFoundException) {
                                pickerOpen = false
                                pickerError = context.getString(R.string.settings_avatar_picker_open_failed)
                            } catch (_: SecurityException) {
                                pickerOpen = false
                                pickerError = context.getString(R.string.settings_avatar_picker_no_permission)
                            }
                        }
                    },
                    enabled = enabled,
                    loading = isImporting,
                    style = MochiButtonStyle.Filled,
                    minHeight = 42.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    yieldToScroll = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_custom_avatar_import"),
                ) {
                    Text(
                        text = if (isImporting) {
                            stringResource(R.string.settings_avatar_importing)
                        } else {
                            stringResource(R.string.settings_avatar_choose_from_gallery)
                        },
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = if (enabled) colors.onBrandPrimary else colors.onBrandPrimary.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val isResetting = operation.busy == AvatarOperation.RESET
                if (path != null || isResetting) {
                    WeiloMochiButton(
                        onClick = {
                            pickerError = null
                            viewModel.clearCustomAvatar()
                        },
                        enabled = enabled,
                        loading = isResetting,
                        style = MochiButtonStyle.Tonal,
                        destructive = true,
                        minHeight = 42.dp,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        yieldToScroll = true,
                        modifier = Modifier.testTag("settings_custom_avatar_reset"),
                    ) {
                        Text(
                            text = if (isResetting) {
                                stringResource(R.string.settings_avatar_resetting)
                            } else {
                                stringResource(R.string.settings_avatar_reset_default)
                            },
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = if (enabled) colors.destructive else colors.destructive.copy(alpha = 0.5f),
                            maxLines = 1,
                        )
                    }
                }
            }
            (pickerError ?: operation.message)?.let { message ->
                Text(
                    text = message,
                    style = AmTheme.typography.caption1,
                    color = if (pickerError != null || operation.isError) colors.destructive else colors.brandText,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}
