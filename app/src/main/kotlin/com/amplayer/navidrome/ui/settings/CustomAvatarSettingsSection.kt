package com.amplayer.navidrome.ui.settings

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.ui.AvatarOperation
import com.amplayer.navidrome.ui.SettingsNavigationRow
import com.amplayer.navidrome.ui.SettingsSectionHeader
import com.amplayer.navidrome.ui.UiSettingsViewModel

@Composable
fun CustomAvatarSettingsSection(viewModel: UiSettingsViewModel, modifier: Modifier = Modifier) {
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
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSectionHeader("用户头像")
        AmCard(shape = AmShapes.ContextMenu, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                SettingsNavigationRow(
                    title = if (operation.busy == AvatarOperation.IMPORT) "正在导入头像…" else "从图库选择头像",
                    titleColor = colors.brandPrimary,
                    testTag = "settings_custom_avatar_import",
                    enabled = enabled,
                ) {
                    if (!pickerOpen) {
                        pickerError = null
                        pickerOpen = true
                        try {
                            picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                        } catch (_: ActivityNotFoundException) {
                            pickerOpen = false
                            pickerError = "无法打开系统图库"
                        } catch (_: SecurityException) {
                            pickerOpen = false
                            pickerError = "没有权限打开系统图库"
                        }
                    }
                }
                if (path != null || operation.busy == AvatarOperation.RESET) {
                    AmHairlineDivider()
                    SettingsNavigationRow(
                        title = if (operation.busy == AvatarOperation.RESET) "正在恢复…" else "恢复默认头像",
                        titleColor = colors.destructive,
                        testTag = "settings_custom_avatar_reset",
                        enabled = enabled,
                    ) {
                        pickerError = null
                        viewModel.clearCustomAvatar()
                    }
                }
                (pickerError ?: operation.message)?.let { message ->
                    Text(
                        text = message,
                        style = AmTheme.typography.caption1,
                        color = if (pickerError != null || operation.isError) colors.destructive else colors.brandPrimary,
                        modifier = Modifier.padding(bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }
    }
}
