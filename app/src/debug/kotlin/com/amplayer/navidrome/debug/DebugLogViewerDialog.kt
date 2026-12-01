package com.amplayer.navidrome.debug

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Debug-only diagnostic log & crash report viewer launched from the expanded [DebugPerfHudOverlay].
 * Supports one-tap Copy to clipboard, Share via `FileProvider`/`ACTION_SEND`, and Clear.
 */
@Composable
internal fun DebugLogViewerDialog(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(DebugEventRecorder.revision()) }
    var copiedNotice by remember { mutableStateOf(false) }

    val reportText = remember(refreshTick) {
        DebugEventRecorder.buildDiagnosticReport()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xF216161A),
        titleContentColor = Color.White,
        textContentColor = Color(0xE6FFFFFF),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (DebugEventRecorder.hasCrashLog()) {
                        "调试日志 & 上次崩溃报告"
                    } else {
                        "调试操作轨迹日志"
                    },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (DebugEventRecorder.hasCrashLog()) Color(0xFFFF453A) else Color.White,
                    modifier = Modifier.testTag("debug_log_viewer"),
                )
                if (copiedNotice) {
                    Text(
                        text = "已复制到剪贴板",
                        fontSize = 11.sp,
                        color = Color(0xFF30D158),
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 380.dp)
                    .clip(ContinuousRoundedRectangle(10.dp))
                    .background(Color(0xFF0D0D10))
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp),
            ) {
                Text(
                    text = reportText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    color = Color(0xE6E5E5EA),
                )
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = {
                        DebugEventRecorder.copyReportToClipboard(context)
                        copiedNotice = true
                    },
                ) {
                    Text("复制", color = Color(0xFFFB5C74), fontWeight = FontWeight.SemiBold)
                }
                TextButton(
                    onClick = {
                        DebugEventRecorder.shareReport(context)
                    },
                ) {
                    Text("分享", color = Color(0xFF64D2FF), fontWeight = FontWeight.SemiBold)
                }
                TextButton(onClick = onDismiss) {
                    Text("关闭", color = Color.White)
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    DebugEventRecorder.clearLogs()
                    copiedNotice = false
                    refreshTick = DebugEventRecorder.revision()
                },
            ) {
                Text("清空", color = Color(0x99FFFFFF))
            }
        },
    )
}
