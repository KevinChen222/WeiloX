package com.amplayer.navidrome.ui.settings

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.automation.mcp.LoopbackMcpServer
import com.amplayer.navidrome.core.automation.mcp.LoopbackMcpServerState
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.debug.DebugEventRecorder
import kotlinx.coroutines.flow.MutableStateFlow
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.theme.MochiTheme

@Composable
internal fun AdbMcpBridgeCard(
    sessionManager: AdbAutomationSessionManager?,
    mcpServer: LoopbackMcpServer?,
    snapshot: AdbSessionSnapshot,
) {
    if (!snapshot.isActive || !snapshot.mcpBridgeEnabled) return

    val context = LocalContext.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    val fallbackState = remember { MutableStateFlow(LoopbackMcpServerState()) }
    val serverState by (mcpServer?.serverState ?: fallbackState).collectAsStateWithLifecycle()
    val boundPort = serverState.port
    val isRunning = serverState.isRunning && boundPort != null
    val endpointText = if (isRunning) {
        stringResource(R.string.settings_adb_mcp_endpoint_value, boundPort)
    } else {
        stringResource(R.string.settings_adb_mcp_status_starting)
    }
    val forwardCommand = boundPort?.let { "adb forward tcp:$it tcp:$it" }
    val maskedToken = stringResource(
        R.string.settings_adb_mcp_token_masked,
        snapshot.mcpTokenFingerprint ?: "----",
    )

    WeiloMochiListSection(
        header = stringResource(R.string.settings_adb_mcp_card_header),
        footer = stringResource(R.string.settings_adb_mcp_card_footer),
        modifier = Modifier.testTag("settings_adb_mcp_bridge_card"),
    ) {
        WeiloMochiListRow(
            title = stringResource(R.string.settings_adb_mcp_endpoint_title),
            subtitle = endpointText,
            trailing = {
                MochiListStatusChip(
                    text = stringResource(
                        if (isRunning) R.string.settings_adb_mcp_status_running else R.string.settings_adb_mcp_status_starting,
                    ),
                    containerColor = if (isRunning) {
                        colors.brandPrimary.copy(alpha = if (colors.isDark) 0.24f else 0.14f)
                    } else {
                        colors.labelTertiary.copy(alpha = if (colors.isDark) 0.20f else 0.12f)
                    },
                    contentColor = if (isRunning) colors.brandPrimary else colors.labelSecondary,
                    modifier = Modifier.testTag("settings_adb_mcp_status_chip"),
                )
            },
            modifier = Modifier.testTag("settings_adb_mcp_endpoint_row"),
        )
        if (forwardCommand != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_adb_mcp_forward_title),
                    style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.Medium),
                    color = colors.labelSecondary,
                )
                Text(
                    text = forwardCommand,
                    style = MochiTheme.textStyles.footnote.copy(fontFamily = FontFamily.Monospace),
                    color = colors.labelPrimary,
                    modifier = Modifier.testTag("settings_adb_mcp_forward_command"),
                )
                WeiloMochiButton(
                    onClick = {
                        copyTextToClipboard(
                            context = context,
                            label = "adb_mcp_forward",
                            text = forwardCommand,
                            sensitive = false,
                        )
                        toastController.showSuccess(
                            context.getString(R.string.settings_adb_mcp_forward_copied_toast),
                        )
                    },
                    style = MochiButtonStyle.Tonal,
                    hapticOnClick = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_adb_mcp_copy_forward_button"),
                ) {
                    Text(
                        text = stringResource(R.string.settings_adb_mcp_copy_forward_button),
                        style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WeiloMochiListRow(
                title = stringResource(R.string.settings_adb_mcp_token_title),
                value = maskedToken,
                modifier = Modifier.testTag("settings_adb_mcp_token_masked_row"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WeiloMochiButton(
                    onClick = {
                        // Read raw token strictly inside an explicit human button press; never bind to UI state or semantics.
                        val token = sessionManager?.readMcpBearerTokenForLocalUi()
                        if (token != null) {
                            copyTextToClipboard(
                                context = context,
                                label = "adb_mcp_bearer_token",
                                text = token,
                                sensitive = true,
                            )
                            toastController.showSuccess(
                                context.getString(R.string.settings_adb_mcp_token_copied_toast),
                            )
                        }
                    },
                    enabled = snapshot.hasMcpBearerToken,
                    style = MochiButtonStyle.Filled,
                    hapticOnClick = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_adb_mcp_copy_token_button"),
                ) {
                    Text(
                        text = stringResource(R.string.settings_adb_mcp_copy_token_button),
                        style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
                WeiloMochiButton(
                    onClick = {
                        val rotated = sessionManager?.rotateMcpBearerToken()
                        if (rotated != null) {
                            DebugEventRecorder.log("SETTINGS", "ADB MCP bearer token rotated")
                            toastController.showInfo(
                                context.getString(R.string.settings_adb_mcp_token_rotated_toast),
                            )
                        }
                    },
                    enabled = snapshot.hasMcpBearerToken,
                    style = MochiButtonStyle.Tonal,
                    hapticOnClick = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_adb_mcp_rotate_token_button"),
                ) {
                    Text(
                        text = stringResource(R.string.settings_adb_mcp_rotate_token_button),
                        style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

private fun copyTextToClipboard(
    context: Context,
    label: String,
    text: String,
    sensitive: Boolean,
) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    val clip = ClipData.newPlainText(label, text)
    if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clipboard.setPrimaryClip(clip)
}
