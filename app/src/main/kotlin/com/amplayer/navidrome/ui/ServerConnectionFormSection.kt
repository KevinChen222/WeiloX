package com.amplayer.navidrome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmSegmentedControl
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.AuthMode
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.persistentListOf

internal val ServerFormCardShape = ContinuousRoundedRectangle(20.dp)
internal val ServerFormPrimaryButtonShape = ContinuousRoundedRectangle(14.dp)

/**
 * Stable testTag and state-transition contract shared between [OnboardingServerScreen],
 * [AddServerScreen], and form consistency tests.
 */
internal object ServerFormContract {
    const val TAG_NAME_INPUT = "server_name_input"
    const val TAG_URL_INPUT = "server_url_input"
    const val TAG_SINGLE_FALLBACK_INPUT = "server_fallback_url_input"
    const val TAG_USERNAME_INPUT = "server_username_input"
    const val TAG_AUTH_SEGMENTED = "server_auth_mode_segmented"
    const val TAG_AUTH_PASSWORD = "server_auth_password"
    const val TAG_AUTH_API_KEY = "server_auth_api_key"
    const val TAG_SECRET_INPUT = "server_secret_input"
    const val TAG_ALLOW_HTTP_TOGGLE = "server_allow_http_toggle"
    const val TAG_ERROR_MESSAGE = "server_error_message"
    const val TAG_SAVE_BUTTON = "server_save_button"
    const val TAG_SAVE_ONLY_BUTTON = "server_save_only_button"
    const val TAG_TOFU_CONFIRM_BUTTON = "server_tofu_confirm_button"

    fun fallbackInputTag(index: Int): String = "server_fallback_url_input_$index"

    fun authOptionTag(index: Int): String = if (index == 0) TAG_AUTH_PASSWORD else TAG_AUTH_API_KEY

    fun authModeForIndex(index: Int): AuthMode =
        if (index == 0) AuthMode.SUBSONIC_TOKEN_SALT else AuthMode.OPEN_SUBSONIC_API_KEY

    fun indexForAuthMode(authMode: AuthMode): Int =
        if (authMode == AuthMode.SUBSONIC_TOKEN_SALT) 0 else 1

    fun resolveSecretAfterAuthModeChange(
        currentMode: AuthMode,
        nextMode: AuthMode,
        currentSecret: String,
    ): String = if (nextMode != currentMode) "" else currentSecret

    fun isFormEnabled(formState: ServerFormUiState): Boolean =
        !formState.isSubmitting && formState.pendingTofuCert == null
}

/**
 * Tracks local dismissal of stale [ServerFormUiState.errorMessage] values when any input changes,
 * while automatically re-showing errors when a new error arrives or submission is retried.
 */
internal class ServerFormErrorVisibilityState {
    private var lastObservedError: String? = null
    private var lastObservedSubmitting: Boolean = false
    var isDismissed by mutableStateOf(false)
        private set

    fun sync(errorMessage: String?, isSubmitting: Boolean) {
        if (errorMessage != lastObservedError || (isSubmitting && !lastObservedSubmitting)) {
            isDismissed = false
        }
        lastObservedError = errorMessage
        lastObservedSubmitting = isSubmitting
    }

    fun dismiss() {
        isDismissed = true
    }

    fun resetForSubmission() {
        isDismissed = false
    }

    fun displayedError(errorMessage: String?): String? =
        errorMessage?.takeIf { it.isNotBlank() && !isDismissed }
}

@Composable
internal fun rememberServerFormErrorVisibility(
    errorMessage: String?,
    isSubmitting: Boolean,
): ServerFormErrorVisibilityState {
    val state = remember { ServerFormErrorVisibilityState() }
    state.sync(errorMessage = errorMessage, isSubmitting = isSubmitting)
    return state
}

/**
 * Shared white/dark Apple Music card surface used across onboarding and settings server forms.
 */
@Composable
internal fun ServerFormCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = AmTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ServerFormCardShape)
            .background(colors.surfaceCard, ServerFormCardShape)
            .border(0.5.dp, colors.glassBorderHighlight, ServerFormCardShape)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

/**
 * Shared server identity (name) input card rendered directly above the multi-route editor so both
 * [OnboardingServerScreen] and [AddServerScreen] present identical field ordering.
 */
@Composable
internal fun ServerIdentityFormCard(
    name: String,
    onNameChange: (String) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onAnyInputEdited: () -> Unit = {},
) {
    ServerFormCard(modifier = modifier) {
        ServerFormTextField(
            value = name,
            onValueChange = {
                onNameChange(it)
                onAnyInputEdited()
            },
            label = stringResource(R.string.server_settings_name),
            tag = ServerFormContract.TAG_NAME_INPUT,
            enabled = enabled,
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next,
        )
    }
}

/**
 * Unified Account & Authentication form card shared by [OnboardingServerScreen] and [AddServerScreen].
 * Enforces identical field ordering, bilingual labels, `AmSegmentedControl` auth switching
 * (automatically clearing stale credentials on mode change), IME progression, and submit/TOFU locking.
 */
@Composable
internal fun ServerAccountFormCard(
    username: String,
    onUsernameChange: (String) -> Unit,
    authMode: AuthMode,
    onAuthModeChange: (AuthMode) -> Unit,
    secret: String,
    onSecretChange: (String) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.server_settings_remote),
    keepCredentialHint: String? = null,
    onAnyInputEdited: () -> Unit = {},
    onImeDone: () -> Unit = {},
) {
    val colors = AmTheme.colors
    val focusManager = LocalFocusManager.current
    val passwordAuthLabel = stringResource(R.string.server_settings_auth_password)
    val apiKeyAuthLabel = stringResource(R.string.server_settings_auth_key)
    val authModeLabels = remember(passwordAuthLabel, apiKeyAuthLabel) {
        persistentListOf(passwordAuthLabel, apiKeyAuthLabel)
    }

    ServerFormCard(modifier = modifier) {
        Text(
            text = title,
            style = AmTheme.typography.headline,
            color = colors.labelPrimary,
        )

        ServerFormTextField(
            value = username,
            onValueChange = {
                onUsernameChange(it)
                onAnyInputEdited()
            },
            label = stringResource(R.string.server_settings_username),
            tag = ServerFormContract.TAG_USERNAME_INPUT,
            enabled = enabled,
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next,
        )

        AmSegmentedControl(
            options = authModeLabels,
            selectedIndex = ServerFormContract.indexForAuthMode(authMode),
            onSelectIndex = { index ->
                val nextMode = ServerFormContract.authModeForIndex(index)
                if (nextMode != authMode) {
                    val clearedSecret = ServerFormContract.resolveSecretAfterAuthModeChange(
                        currentMode = authMode,
                        nextMode = nextMode,
                        currentSecret = secret,
                    )
                    onAuthModeChange(nextMode)
                    if (clearedSecret != secret) {
                        onSecretChange(clearedSecret)
                    }
                    onAnyInputEdited()
                }
            },
            enabled = enabled,
            optionTestTag = ServerFormContract::authOptionTag,
            modifier = Modifier.testTag(ServerFormContract.TAG_AUTH_SEGMENTED),
        )

        OutlinedTextField(
            value = secret,
            onValueChange = {
                onSecretChange(it)
                onAnyInputEdited()
            },
            enabled = enabled,
            label = {
                Text(
                    stringResource(
                        if (authMode == AuthMode.SUBSONIC_TOKEN_SALT) {
                            R.string.server_settings_password
                        } else {
                            R.string.server_settings_auth_key
                        },
                    ),
                )
            },
            supportingText = keepCredentialHint?.let { hint ->
                { Text(hint, color = colors.labelSecondary) }
            },
            singleLine = true,
            shape = AmShapes.SearchField,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    focusManager.clearFocus()
                    onImeDone()
                },
            ),
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(ServerFormContract.TAG_SECRET_INPUT)
                .scrollIntoViewOnFocus(),
        )
    }
}

/**
 * Legacy composite card retained for compatibility if referenced directly.
 */
@Composable
internal fun ServerConnectionFormCard(
    name: String,
    onNameChange: (String) -> Unit,
    primaryUrl: String,
    onPrimaryUrlChange: (String) -> Unit,
    username: String,
    onUsernameChange: (String) -> Unit,
    authMode: AuthMode,
    onAuthModeChange: (AuthMode) -> Unit,
    secret: String,
    onSecretChange: (String) -> Unit,
    enabled: Boolean,
    fallbackSection: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.server_settings_remote),
    keepCredentialHint: String? = null,
    onAnyInputEdited: () -> Unit = {},
    onImeDone: () -> Unit = {},
) {
    val colors = AmTheme.colors
    val focusManager = LocalFocusManager.current
    val passwordAuthLabel = stringResource(R.string.server_settings_auth_password)
    val apiKeyAuthLabel = stringResource(R.string.server_settings_auth_key)
    val authModeLabels = remember(passwordAuthLabel, apiKeyAuthLabel) {
        persistentListOf(passwordAuthLabel, apiKeyAuthLabel)
    }

    ServerFormCard(modifier = modifier) {
        Text(
            text = title,
            style = AmTheme.typography.headline,
            color = colors.labelPrimary,
        )

        ServerFormTextField(
            value = name,
            onValueChange = {
                onNameChange(it)
                onAnyInputEdited()
            },
            label = stringResource(R.string.server_settings_name),
            tag = ServerFormContract.TAG_NAME_INPUT,
            enabled = enabled,
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next,
        )

        ServerFormTextField(
            value = primaryUrl,
            onValueChange = {
                onPrimaryUrlChange(it)
                onAnyInputEdited()
            },
            label = stringResource(R.string.server_settings_primary),
            placeholder = stringResource(R.string.server_settings_primary_placeholder),
            tag = ServerFormContract.TAG_URL_INPUT,
            enabled = enabled,
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Next,
        )

        fallbackSection()

        ServerFormTextField(
            value = username,
            onValueChange = {
                onUsernameChange(it)
                onAnyInputEdited()
            },
            label = stringResource(R.string.server_settings_username),
            tag = ServerFormContract.TAG_USERNAME_INPUT,
            enabled = enabled,
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next,
        )

        AmSegmentedControl(
            options = authModeLabels,
            selectedIndex = ServerFormContract.indexForAuthMode(authMode),
            onSelectIndex = { index ->
                val nextMode = ServerFormContract.authModeForIndex(index)
                if (nextMode != authMode) {
                    val clearedSecret = ServerFormContract.resolveSecretAfterAuthModeChange(
                        currentMode = authMode,
                        nextMode = nextMode,
                        currentSecret = secret,
                    )
                    onAuthModeChange(nextMode)
                    if (clearedSecret != secret) {
                        onSecretChange(clearedSecret)
                    }
                    onAnyInputEdited()
                }
            },
            enabled = enabled,
            optionTestTag = ServerFormContract::authOptionTag,
            modifier = Modifier.testTag(ServerFormContract.TAG_AUTH_SEGMENTED),
        )

        OutlinedTextField(
            value = secret,
            onValueChange = {
                onSecretChange(it)
                onAnyInputEdited()
            },
            enabled = enabled,
            label = {
                Text(
                    stringResource(
                        if (authMode == AuthMode.SUBSONIC_TOKEN_SALT) {
                            R.string.server_settings_password
                        } else {
                            R.string.server_settings_auth_key
                        },
                    ),
                )
            },
            supportingText = keepCredentialHint?.let { hint ->
                { Text(hint, color = colors.labelSecondary) }
            },
            singleLine = true,
            shape = AmShapes.SearchField,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    focusManager.clearFocus()
                    onImeDone()
                },
            ),
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(ServerFormContract.TAG_SECRET_INPUT)
                .scrollIntoViewOnFocus(),
        )
    }
}

@Composable
internal fun ServerFormTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    tag: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    supportingText: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
) {
    val colors = AmTheme.colors
    val focusManager = LocalFocusManager.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = placeholder?.let { hint -> { Text(hint) } },
        supportingText = supportingText?.let { help -> { Text(help, color = colors.labelSecondary) } },
        enabled = enabled,
        singleLine = true,
        shape = AmShapes.SearchField,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType,
            imeAction = imeAction,
        ),
        keyboardActions = KeyboardActions(
            onNext = { focusManager.moveFocus(FocusDirection.Next) },
            onDone = { focusManager.clearFocus() },
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag(tag)
            .scrollIntoViewOnFocus(),
    )
}

/**
 * Whole-row accessible toggle for opting into plaintext HTTP on trusted local networks / VPNs.
 */
@Composable
internal fun ServerHttpToggleRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    tag: String = ServerFormContract.TAG_ALLOW_HTTP_TOGGLE,
) {
    val colors = AmTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(AmShapes.SearchField)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .testTag(tag)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.server_settings_http),
                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                color = if (enabled) colors.labelPrimary else colors.labelSecondary,
            )
            Text(
                text = stringResource(R.string.server_settings_http_help),
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onBrandPrimary,
                checkedTrackColor = colors.brandPrimary,
            ),
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

/**
 * Shared TOFU self-signed TLS certificate confirmation dialog using bilingual resources,
 * tabular monospace SHA-256 fingerprint display, and WCAG AA destructive/brandText accents.
 * Supports both server-level and single-endpoint certificate confirmation.
 */
@Composable
internal fun ServerTofuConfirmDialog(
    pending: PendingTofuCertificate?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (pending == null) return
    val colors = AmTheme.colors
    val bodyText = if (!pending.endpointLabel.isNullOrBlank()) {
        stringResource(R.string.server_settings_tofu_endpoint_body, pending.endpointLabel)
    } else {
        stringResource(R.string.server_settings_tofu_body)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceCard,
        titleContentColor = colors.labelPrimary,
        textContentColor = colors.labelSecondary,
        title = {
            Text(
                text = stringResource(R.string.server_settings_tofu_title),
                style = AmTheme.typography.headline,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = bodyText,
                    style = AmTheme.typography.subhead,
                )
                Text(
                    text = stringResource(R.string.server_settings_tofu_subject, pending.subject),
                    style = AmTheme.typography.caption1,
                    color = colors.labelPrimary,
                )
                Text(
                    text = stringResource(R.string.server_settings_tofu_issuer, pending.issuer),
                    style = AmTheme.typography.caption1,
                    color = colors.labelPrimary,
                )
                Text(
                    text = pending.sha256Fingerprint,
                    style = AmTheme.typography.caption1.tabularNumbers.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = colors.brandText,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AmShapes.SearchField)
                        .background(colors.surfaceElevated, AmShapes.SearchField)
                        .border(0.5.dp, colors.glassBorderHighlight, AmShapes.SearchField)
                        .padding(8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag(ServerFormContract.TAG_TOFU_CONFIRM_BUTTON),
            ) {
                Text(
                    text = stringResource(R.string.server_settings_tofu_confirm),
                    color = colors.destructive,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.server_settings_cancel),
                    color = colors.labelSecondary,
                )
            }
        },
    )
}

@Composable
internal fun Modifier.scrollIntoViewOnFocus(): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var isFocused by remember { mutableStateOf(false) }
    val keyboardInset = if (isFocused) WindowInsets.ime.getBottom(LocalDensity.current) else 0
    LaunchedEffect(isFocused, keyboardInset) {
        if (isFocused) requester.bringIntoView()
    }
    return bringIntoViewRequester(requester).onFocusChanged { isFocused = it.hasFocus }
}

/**
 * Unified WCAG AA destructive error banner shared across Onboarding, Add/Edit Server,
 * and Server Management screens.
 */
@Composable
internal fun ServerFormError(
    message: String,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val bannerBackground = colors.destructive.copy(alpha = if (colors.isDark) 0.10f else 0.08f)
    val bannerBorder = colors.destructive.copy(alpha = if (colors.isDark) 0.28f else 0.22f)
    Text(
        text = message,
        style = AmTheme.typography.subhead,
        color = colors.destructive,
        modifier = modifier
            .fillMaxWidth()
            .testTag(ServerFormContract.TAG_ERROR_MESSAGE)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .clip(AmShapes.SearchField)
            .background(bannerBackground, AmShapes.SearchField)
            .border(0.5.dp, bannerBorder, AmShapes.SearchField)
            .padding(10.dp),
    )
}
