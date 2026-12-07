package com.amplayer.navidrome.ui.settings

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.data.CustomFontManager
import com.amplayer.navidrome.data.CustomFontValidation
import com.amplayer.navidrome.ui.CustomFontFeedback
import com.amplayer.navidrome.ui.CustomFontOperation
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiButtonStyle

private val FontCardShape = ContinuousRoundedRectangle(18.dp)
private val FontPreviewShape = ContinuousRoundedRectangle(12.dp)

@Composable
fun CustomFontSettingsSection(
    viewModel: UiSettingsViewModel,
    modifier: Modifier = Modifier,
    showSectionHeader: Boolean = true,
) {
    val prefs by viewModel.uiPrefs.collectAsStateWithLifecycle()
    val operation by viewModel.customFontOperation.collectAsStateWithLifecycle()
    val colors = AmTheme.colors
    val context = LocalContext.current.applicationContext
    val manager = remember(context) { CustomFontManager(context) }

    val fontPath = prefs.customFontPath?.takeIf { it.isNotBlank() }
    var previewFamily by remember(fontPath, manager) { mutableStateOf<FontFamily?>(null) }
    var previewLoading by remember(fontPath, manager) { mutableStateOf(fontPath != null) }
    LaunchedEffect(fontPath, manager) {
        if (fontPath != null) {
            previewFamily = withContext(Dispatchers.IO) {
                try {
                    manager.loadComposeFontFamily(fontPath)
                } catch (_: SecurityException) {
                    null
                }
            }
            previewLoading = false
        }
    }
    val previewUnavailable = fontPath != null && !previewLoading && previewFamily == null
    val activeFontLabel = when {
        fontPath == null || previewUnavailable -> "系统默认"
        else -> prefs.customFontName?.takeIf { it.isNotBlank() } ?: CustomFontValidation.DEFAULT_DISPLAY_NAME
    }
    val previewDescription = when {
        previewLoading -> "加载中…"
        previewUnavailable -> "字体不可用，已回退至系统默认"
        else -> null
    }

    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var pickerError by rememberSaveable { mutableStateOf<String?>(null) }
    val feedback = pickerError?.let { CustomFontFeedback(it, isError = true) } ?: operation.feedback
    val controlsEnabled = !pickerOpen && operation.busy == null
    val fontPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        pickerOpen = false
        if (uri != null) viewModel.importCustomFont(uri)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_custom_font_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showSectionHeader) {
            Text(
                text = "字体",
                style = AmTheme.typography.caption1.copy(
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.2.sp,
                ),
                color = colors.labelSecondary,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }

        AmCard(shape = FontCardShape, modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "当前字体",
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                        color = colors.labelPrimary,
                    )
                    Text(
                        text = activeFontLabel,
                        style = AmTheme.typography.subhead,
                        color = if (previewFamily != null) colors.brandText else colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .padding(start = 12.dp)
                            .testTag("settings_custom_font_status"),
                    )
                }

                // Live preview showing CJK, Latin, digits, and weight hierarchy so users can
                // immediately verify custom glyphs alongside automatic system fallback.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(FontPreviewShape)
                        .background(colors.surfaceElevated, FontPreviewShape)
                        .border(0.5.dp, colors.glassBorderHighlight, FontPreviewShape)
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                        .testTag("settings_custom_font_preview"),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "你好世界 · WeiloX 1234",
                        style = AmTheme.typography.headline.tabularNumbers,
                        fontFamily = previewFamily ?: FontFamily.Default,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    previewDescription?.let { desc ->
                        Text(
                            text = desc,
                            style = AmTheme.typography.caption1,
                            fontFamily = previewFamily ?: FontFamily.Default,
                            color = colors.labelSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                AmHairlineDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val isImporting = operation.busy == CustomFontOperation.IMPORT
                    WeiloMochiButton(
                        onClick = {
                            if (!pickerOpen && viewModel.customFontOperation.value.busy == null) {
                                pickerOpen = true
                                pickerError = null
                                try {
                                    fontPickerLauncher.launch(CustomFontValidation.PICKER_MIME_TYPES)
                                } catch (_: ActivityNotFoundException) {
                                    pickerOpen = false
                                    pickerError = "无法打开系统文件选择器"
                                } catch (_: SecurityException) {
                                    pickerOpen = false
                                    pickerError = "没有权限打开系统文件选择器"
                                } catch (_: IllegalStateException) {
                                    pickerOpen = false
                                    pickerError = "无法打开系统文件选择器"
                                }
                            }
                        },
                        enabled = controlsEnabled,
                        loading = isImporting,
                        style = MochiButtonStyle.Filled,
                        minHeight = 42.dp,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        yieldToScroll = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_custom_font_import"),
                    ) {
                        Text(
                            text = if (isImporting) "正在导入…" else "导入字体",
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = if (controlsEnabled) colors.onBrandPrimary else colors.onBrandPrimary.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    val isResetting = operation.busy == CustomFontOperation.RESET
                    if (fontPath != null || isResetting) {
                        WeiloMochiButton(
                            onClick = {
                                if (!pickerOpen) {
                                    pickerError = null
                                    viewModel.clearCustomFont()
                                }
                            },
                            enabled = controlsEnabled,
                            loading = isResetting,
                            style = MochiButtonStyle.Tonal,
                            destructive = true,
                            minHeight = 42.dp,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            yieldToScroll = true,
                            modifier = Modifier.testTag("settings_custom_font_reset"),
                        ) {
                            Text(
                                text = if (isResetting) "正在恢复…" else "恢复默认",
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                color = if (controlsEnabled) colors.destructive else colors.destructive.copy(alpha = 0.5f),
                                maxLines = 1,
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = feedback != null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    feedback?.let { status ->
                        Text(
                            text = status.text,
                            style = AmTheme.typography.caption1,
                            color = if (status.isError) colors.destructive else colors.brandText,
                            modifier = Modifier
                                .testTag("settings_custom_font_feedback")
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
        }
    }
}
