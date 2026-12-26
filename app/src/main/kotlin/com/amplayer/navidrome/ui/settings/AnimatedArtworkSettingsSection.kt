package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTextField
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.data.AnimatedArtworkPreferencesRepository
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.SettingsToggleRow
import com.amplayer.navidrome.ui.artwork.AnimatedArtworkEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text

internal const val TARGET_ANIMATED_ARTWORK_ENABLED: String = "settings.appearance.animated_artwork_enabled"
internal const val TARGET_ANIMATED_ARTWORK_WIFI_ONLY: String = "settings.appearance.animated_artwork_wifi_only"
internal const val TARGET_ANIMATED_ARTWORK_EXTERNAL_ENABLED: String = "settings.appearance.animated_artwork_external_enabled"
internal const val TARGET_ANIMATED_ARTWORK_EXTERNAL_URL: String = "settings.appearance.animated_artwork_external_url"

@Composable
internal fun AnimatedArtworkSettingsSection(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val repo: AnimatedArtworkPreferencesRepository? = remember(context) {
        try {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                AnimatedArtworkEntryPoint::class.java,
            ).animatedArtworkPreferencesRepository()
        } catch (_: Throwable) {
            null
        }
    }
    val prefs by (repo?.preferences ?: remember { MutableStateFlow(AnimatedArtworkPrefsSnapshot()) })
        .collectAsStateWithLifecycle(initialValue = AnimatedArtworkPrefsSnapshot())
    val scope = rememberCoroutineScope()
    val toastController = LocalWeiloToastController.current
    val savedMsg = stringResource(R.string.settings_animated_artwork_external_url_saved)
    val clearedMsg = stringResource(R.string.settings_animated_artwork_external_url_cleared)
    val invalidMsg = stringResource(R.string.settings_animated_artwork_external_url_invalid)

    AnimatedArtworkSettingsContent(
        prefs = prefs,
        onSetEnabled = { enabled ->
            DebugEventRecorder.log("SETTINGS", "AnimatedArtworkEnabled -> $enabled")
            scope.launch { repo?.setEnabled(enabled) }
        },
        onSetWifiOnly = { wifiOnly ->
            DebugEventRecorder.log("SETTINGS", "AnimatedArtworkWifiOnly -> $wifiOnly")
            scope.launch { repo?.setWifiOnly(wifiOnly) }
        },
        onSetExternalEnabled = { externalEnabled ->
            DebugEventRecorder.log("SETTINGS", "AnimatedArtworkExternalEnabled -> $externalEnabled")
            scope.launch { repo?.setExternalSourceEnabled(externalEnabled) }
        },
        onSaveExternalUrl = { rawUrl ->
            scope.launch {
                val ok = repo?.setExternalEndpointUrl(rawUrl) ?: false
                if (!ok) {
                    toastController.showError(invalidMsg)
                } else if (rawUrl.trim().isEmpty()) {
                    toastController.showSuccess(clearedMsg)
                } else {
                    toastController.showSuccess(savedMsg)
                }
            }
        },
        modifier = modifier,
    )
}

@Composable
internal fun AnimatedArtworkSettingsContent(
    prefs: AnimatedArtworkPrefsSnapshot,
    onSetEnabled: (Boolean) -> Unit,
    onSetWifiOnly: (Boolean) -> Unit,
    onSetExternalEnabled: (Boolean) -> Unit,
    onSaveExternalUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    var draftUrl by remember(prefs.externalEndpointUrl) { mutableStateOf(prefs.externalEndpointUrl) }
    val trimmedDraft = draftUrl.trim()
    val isUrlValid = trimmedDraft.isEmpty() ||
        AnimatedArtworkPrefsSnapshot.sanitizeExternalEndpointUrl(trimmedDraft) != null
    val hasPendingChange = trimmedDraft != prefs.externalEndpointUrl.trim()
    val invalidUrlError = if (!isUrlValid) {
        stringResource(R.string.settings_animated_artwork_external_url_invalid)
    } else {
        null
    }

    WeiloMochiListSection(
        header = stringResource(R.string.settings_animated_artwork_section_header),
        footer = stringResource(R.string.settings_animated_artwork_section_footer),
        modifier = modifier,
    ) {
        SettingsToggleRow(
            title = stringResource(R.string.settings_animated_artwork_enabled_title),
            subtitle = stringResource(R.string.settings_animated_artwork_enabled_subtitle),
            checked = prefs.enabled,
            testTag = "settings_animated_artwork_enabled_switch",
            automationTargetId = TARGET_ANIMATED_ARTWORK_ENABLED,
            onCheckedChange = onSetEnabled,
        )

        if (prefs.enabled) {
            SettingsToggleRow(
                title = stringResource(R.string.settings_animated_artwork_wifi_only_title),
                subtitle = stringResource(R.string.settings_animated_artwork_wifi_only_subtitle),
                checked = prefs.wifiOnly,
                testTag = "settings_animated_artwork_wifi_only_switch",
                automationTargetId = TARGET_ANIMATED_ARTWORK_WIFI_ONLY,
                onCheckedChange = onSetWifiOnly,
            )

            SettingsToggleRow(
                title = stringResource(R.string.settings_animated_artwork_external_enabled_title),
                subtitle = stringResource(R.string.settings_animated_artwork_external_enabled_subtitle),
                checked = prefs.externalSourceEnabled,
                testTag = "settings_animated_artwork_external_enabled_switch",
                automationTargetId = TARGET_ANIMATED_ARTWORK_EXTERNAL_ENABLED,
                onCheckedChange = onSetExternalEnabled,
            )

            if (prefs.externalSourceEnabled) {
                val urlLabel = stringResource(R.string.settings_animated_artwork_external_url_label)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WeiloMochiTextField(
                        value = draftUrl,
                        onValueChange = { draftUrl = it },
                        label = urlLabel,
                        placeholder = stringResource(R.string.settings_animated_artwork_external_url_placeholder),
                        singleLine = true,
                        error = invalidUrlError,
                        maxLength = AnimatedArtworkPrefsSnapshot.MAX_ENDPOINT_URL_LENGTH,
                        modifier = Modifier
                            .fillMaxWidth()
                            .automationTarget(
                                id = TARGET_ANIMATED_ARTWORK_EXTERNAL_URL,
                                type = AutomationTargetType.TEXT_FIELD,
                                label = urlLabel,
                                enabled = true,
                                value = if (prefs.externalEndpointUrl.isNotBlank()) "configured" else "empty",
                            )
                            .testTag("settings_animated_artwork_external_url_input"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        if (prefs.externalEndpointUrl.isNotBlank() || draftUrl.isNotBlank()) {
                            WeiloMochiButton(
                                onClick = {
                                    draftUrl = ""
                                    onSaveExternalUrl("")
                                },
                                style = MochiButtonStyle.Text,
                                minHeight = 36.dp,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                yieldToScroll = true,
                                modifier = Modifier.testTag("settings_animated_artwork_external_url_clear"),
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_animated_artwork_external_url_clear),
                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                                    color = colors.labelSecondary,
                                )
                            }
                        }
                        WeiloMochiButton(
                            onClick = { onSaveExternalUrl(trimmedDraft) },
                            enabled = isUrlValid && hasPendingChange,
                            style = MochiButtonStyle.Text,
                            minHeight = 36.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            yieldToScroll = true,
                            modifier = Modifier.testTag("settings_animated_artwork_external_url_save"),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_animated_artwork_external_url_save),
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isUrlValid && hasPendingChange) colors.brandText else colors.labelTertiary,
                            )
                        }
                    }
                }
            }
        }
    }
}
