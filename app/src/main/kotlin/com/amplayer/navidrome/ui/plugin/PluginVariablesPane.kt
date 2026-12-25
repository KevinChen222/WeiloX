package com.amplayer.navidrome.ui.plugin

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTextField
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.ui.settings.SettingsLiquidActionMenuRow
import com.amplayer.navidrome.ui.settings.buildSettingsLiquidMenuActions
import com.amplayer.navidrome.ui.settings.resolveSettingsLiquidMenuSelection
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiCapsule
import ui.feice.mochi.theme.MochiTheme

@Composable
internal fun rememberLoadedPluginVariableInputs(
    visible: Boolean,
    pluginId: String,
    specs: List<PluginUserVariableSpec>,
    onLoadUserVariables: suspend (pluginId: String) -> Map<String, String>,
): Pair<SnapshotStateMap<String, String>, Boolean> {
    val variableInputs = remember(pluginId) { androidx.compose.runtime.mutableStateMapOf<String, String>() }
    var isVarsLoading by remember(pluginId) { mutableStateOf(false) }
    LaunchedEffect(visible, pluginId, specs.isNotEmpty()) {
        if (!visible || specs.isEmpty()) return@LaunchedEffect
        isVarsLoading = true
        try {
            val saved = onLoadUserVariables(pluginId)
            variableInputs.clear()
            specs.forEach { spec ->
                variableInputs[spec.key] = saved[spec.key].orEmpty()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep empty editable fields on transient read failure.
        } finally {
            isVarsLoading = false
        }
    }
    return variableInputs to isVarsLoading
}

@Composable
internal fun PluginVariablesTabContent(
    pluginId: String,
    specs: List<PluginUserVariableSpec>,
    variableInputs: SnapshotStateMap<String, String>,
    isLoading: Boolean,
    onSaveUserVariables: suspend (pluginId: String, values: Map<String, String>) -> Result<PluginAuthState>,
    onAuthChanged: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    var isVarsSaving by remember(pluginId) { mutableStateOf(false) }
    var varsFeedbackError by remember(pluginId) { mutableStateOf<String?>(null) }
    val coroutineScope = rememberCoroutineScope()
    val toastController = LocalWeiloToastController.current
    val varsSavedToast = stringResource(R.string.plugin_auth_vars_saved)
    val varsClearedToast = stringResource(R.string.plugin_auth_vars_cleared)

    PluginUserVariablesPane(
        specs = specs,
        values = variableInputs,
        isLoading = isLoading,
        isSaving = isVarsSaving,
        errorMessage = varsFeedbackError,
        onValueChange = { key, next ->
            variableInputs[key] = next
            varsFeedbackError = null
        },
        onSave = {
            if (isVarsSaving) return@PluginUserVariablesPane
            coroutineScope.launch {
                isVarsSaving = true
                varsFeedbackError = null
                try {
                    val payload = specs.associate { spec ->
                        spec.key to normalizeVariableValueForSave(spec, variableInputs[spec.key])
                    }
                    onSaveUserVariables(pluginId, payload).onSuccess {
                        toastController.showSuccess(varsSavedToast)
                        onAuthChanged()
                        onDismissRequest()
                    }.onFailure { err ->
                        varsFeedbackError = err.message?.takeIf { it.isNotBlank() }
                            ?: err.javaClass.simpleName
                    }
                } finally {
                    isVarsSaving = false
                }
            }
        },
        onClear = {
            if (isVarsSaving) return@PluginUserVariablesPane
            coroutineScope.launch {
                isVarsSaving = true
                varsFeedbackError = null
                try {
                    specs.forEach { spec ->
                        variableInputs[spec.key] = ""
                    }
                    onSaveUserVariables(pluginId, emptyMap()).onSuccess {
                        toastController.showInfo(varsClearedToast)
                        onAuthChanged()
                    }.onFailure { err ->
                        varsFeedbackError = err.message
                    }
                } finally {
                    isVarsSaving = false
                }
            }
        },
    )
}

@Composable
internal fun PluginUserVariablesPane(
    specs: List<PluginUserVariableSpec>,
    values: Map<String, String>,
    isLoading: Boolean,
    isSaving: Boolean,
    errorMessage: String?,
    onValueChange: (key: String, value: String) -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    val selectPlaceholder = stringResource(R.string.plugin_var_select_placeholder)
    val checkmarkIcon = WeiloMochiIcons.checkmark()
    RegisterAutomationScrollContainer("servers.plugin.variables.list", scrollState = scrollState)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .testTag("plugin_auth_vars_pane")
            .automationTarget("servers.plugin.variables.pane"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 32.dp),
                contentAlignment = Alignment.Center,
            ) {
                WeiloMochiActivityIndicator(size = 24.dp, color = colors.brandPrimary)
            }
        } else {
            WeiloMochiListCard(
                modifier = Modifier.fillMaxWidth(),
                showDividers = false,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    specs.forEach { spec ->
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            when (spec.effectiveType) {
                                PluginVariableType.BOOLEAN -> {
                                    val checked = normalizeBooleanVariableValue(values[spec.key])
                                    val toggleInteraction = remember(spec.key) { MutableInteractionSource() }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("plugin_var_switch_${spec.key}")
                                            .automationTarget(
                                                id = "servers.plugin.variables.toggle",
                                                type = AutomationTargetType.SWITCH,
                                                label = spec.name,
                                                entryId = spec.key,
                                                enabled = !isSaving,
                                                checked = checked,
                                                onClick = { onValueChange(spec.key, formatBooleanVariableValue(!checked)) },
                                            )
                                            .toggleable(
                                                value = checked,
                                                enabled = !isSaving,
                                                interactionSource = toggleInteraction,
                                                indication = null,
                                                role = Role.Switch,
                                                onValueChange = { next ->
                                                    onValueChange(spec.key, formatBooleanVariableValue(next))
                                                },
                                            )
                                            .padding(vertical = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(end = 12.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = spec.name,
                                                style = MochiTheme.textStyles.body,
                                                color = colors.labelPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            spec.hint?.takeIf { it.isNotBlank() }?.let { hintText ->
                                                Text(
                                                    text = hintText,
                                                    style = AmTheme.typography.caption1,
                                                    color = colors.labelSecondary,
                                                    maxLines = 3,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        WeiloMochiSwitch(
                                            checked = checked,
                                            onCheckedChange = { next ->
                                                onValueChange(spec.key, formatBooleanVariableValue(next))
                                            },
                                            enabled = !isSaving,
                                            modifier = Modifier.clearAndSetSemantics {},
                                        )
                                    }
                                }

                                PluginVariableType.SELECT -> {
                                    val rawValue = values[spec.key].orEmpty()
                                    val matchedOption = remember(spec.options, rawValue) {
                                        spec.options.firstOrNull { it.value == rawValue }
                                    }
                                    val displayValue = remember(spec, rawValue, selectPlaceholder) {
                                        resolveSelectVariableRowValue(spec, rawValue, selectPlaceholder)
                                    }
                                    val menuActions = remember(spec.options, matchedOption, checkmarkIcon) {
                                        buildSettingsLiquidMenuActions(
                                            options = spec.options,
                                            current = matchedOption,
                                            label = { it?.label.orEmpty() },
                                            optionTestTag = { opt -> "plugin_var_opt_${spec.key}_${opt?.value.orEmpty()}" },
                                            selectedIcon = checkmarkIcon,
                                        )
                                    }
                                    SettingsLiquidActionMenuRow(
                                        title = spec.name,
                                        currentValue = displayValue,
                                        actions = menuActions,
                                        onAction = { action ->
                                            val chosen = resolveSettingsLiquidMenuSelection(spec.options, action.id)
                                            if (chosen != null) {
                                                onValueChange(spec.key, chosen.value)
                                            }
                                        },
                                        rowTestTag = "plugin_var_select_${spec.key}",
                                        triggerTestTag = "plugin_var_select_trigger_${spec.key}",
                                        anchorId = "plugin_var_select_${spec.key}",
                                        enabled = !isSaving,
                                    )
                                    spec.hint?.takeIf { it.isNotBlank() }?.let { hintText ->
                                        Text(
                                            text = hintText,
                                            style = AmTheme.typography.caption1,
                                            color = colors.labelSecondary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }

                                PluginVariableType.PASSWORD -> {
                                    WeiloMochiTextField(
                                        value = values[spec.key].orEmpty(),
                                        onValueChange = { next -> onValueChange(spec.key, next) },
                                        label = spec.name,
                                        placeholder = spec.hint.orEmpty(),
                                        secure = true,
                                        singleLine = true,
                                        maxLines = 1,
                                        enabled = !isSaving,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("plugin_var_field_${spec.key}")
                                            .automationTarget("servers.plugin.variables.secret_field", entryId = spec.key),
                                    )
                                }

                                PluginVariableType.ENDPOINT_LIST -> {
                                    PluginEndpointListVariableEditor(
                                        spec = spec,
                                        rawValue = values[spec.key].orEmpty(),
                                        enabled = !isSaving,
                                        onValueChange = { next -> onValueChange(spec.key, next) },
                                    )
                                }

                                PluginVariableType.TEXT -> {
                                    val isMultiline = isLikelyLongField(spec)
                                    WeiloMochiTextField(
                                        value = values[spec.key].orEmpty(),
                                        onValueChange = { next -> onValueChange(spec.key, next) },
                                        label = spec.name,
                                        placeholder = spec.hint.orEmpty(),
                                        secure = false,
                                        singleLine = !isMultiline,
                                        maxLines = if (isMultiline) 4 else 1,
                                        enabled = !isSaving,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("plugin_var_field_${spec.key}")
                                            .automationTarget(
                                                id = "servers.plugin.variables.field",
                                                type = AutomationTargetType.TEXT_FIELD,
                                                label = spec.name,
                                                entryId = spec.key,
                                                enabled = !isSaving,
                                                value = values[spec.key].orEmpty(),
                                                onInputText = { next -> onValueChange(spec.key, next) },
                                            ),
                                    )
                                }
                            }

                            spec.safeHelpUrl?.let { safeUrl ->
                                val hostLabel = remember(safeUrl) { extractHelpLinkDisplayHost(safeUrl) }
                                val helpInteraction = remember(spec.key, safeUrl) { MutableInteractionSource() }
                                Row(
                                    modifier = Modifier
                                        .clip(MochiCapsule)
                                        .clickable(
                                            interactionSource = helpInteraction,
                                            indication = null,
                                            role = Role.Button,
                                            onClick = {
                                                runCatching {
                                                    context.startActivity(
                                                        Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)),
                                                    )
                                                }
                                            },
                                        )
                                        .padding(vertical = 2.dp)
                                        .testTag("plugin_var_help_${spec.key}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    WeiloMochiIcon(
                                        spec = WeiloMochiIcons.Link,
                                        tint = colors.brandText,
                                        size = 13.dp,
                                    )
                                    Text(
                                        text = stringResource(R.string.plugin_var_help_link, hostLabel),
                                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                                        color = colors.brandText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                WeiloMochiTipBanner(
                    title = errorMessage,
                    tone = WeiloTipBannerTone.Error,
                )
            }

            WeiloMochiButton(
                onClick = onSave, enabled = !isSaving, loading = isSaving,
                style = MochiButtonStyle.Filled, hapticOnClick = true,
                modifier = Modifier.fillMaxWidth().testTag("plugin_auth_vars_save_btn").automationTarget("servers.plugin.variables.save", onClick = onSave),
            ) { Text(text = stringResource(R.string.plugin_auth_vars_save), style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold)) }

            WeiloMochiButton(
                onClick = onClear, enabled = !isSaving && values.values.any { it.isNotBlank() },
                style = MochiButtonStyle.Tonal, destructive = true,
                modifier = Modifier.fillMaxWidth().testTag("plugin_auth_vars_clear_btn").automationTarget("servers.plugin.variables.clear", onClick = onClear),
            ) { Text(text = stringResource(R.string.plugin_auth_vars_clear), style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.SemiBold)) }

            Text(
                text = stringResource(R.string.plugin_auth_vars_security_hint),
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

internal fun normalizeBooleanVariableValue(raw: String?): Boolean {
    val cleaned = raw?.trim()?.lowercase(Locale.ROOT) ?: return false
    return cleaned == "true" || cleaned == "1" || cleaned == "yes" || cleaned == "on"
}

internal fun formatBooleanVariableValue(checked: Boolean): String =
    if (checked) "true" else "false"

internal fun normalizeVariableValueForSave(
    spec: PluginUserVariableSpec,
    raw: String?,
): String = when (spec.effectiveType) {
    PluginVariableType.BOOLEAN -> formatBooleanVariableValue(normalizeBooleanVariableValue(raw))
    PluginVariableType.TEXT,
    PluginVariableType.PASSWORD,
    PluginVariableType.SELECT,
    PluginVariableType.ENDPOINT_LIST,
    -> raw.orEmpty().trim()
}

internal fun resolveSelectVariableDisplayValue(
    spec: PluginUserVariableSpec,
    rawValue: String?,
): String? {
    val trimmed = rawValue?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return spec.options.firstOrNull { it.value == trimmed }?.label ?: trimmed
}

internal fun resolveSelectVariableRowValue(
    spec: PluginUserVariableSpec,
    rawValue: String?,
    placeholder: String,
): String = resolveSelectVariableDisplayValue(spec, rawValue) ?: placeholder

internal fun extractHelpLinkDisplayHost(safeUrl: String): String {
    val host = runCatching { URI(safeUrl).host }.getOrNull()?.trim()
    return if (!host.isNullOrBlank()) host else safeUrl.removePrefix("https://").substringBefore('/')
}

private fun isLikelyLongField(spec: PluginUserVariableSpec): Boolean {
    val keyLower = spec.key.lowercase()
    val nameLower = spec.name.lowercase()
    return "cookie" in keyLower || "cookie" in nameLower || "header" in keyLower || "json" in keyLower
}
