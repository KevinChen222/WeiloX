package com.amplayer.navidrome.ui.plugin

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.util.findCause

/**
 * Actionable remediation target derived from a structured [PluginSourceException].
 */
@Immutable
enum class PluginErrorRemediation {
    /** Prompts the user to sign in or re-verify (`AUTH_REQUIRED` / `AUTH_EXPIRED` / `VERIFICATION_REQUIRED` / `STREAM_PROTECTION_REQUIRED`). */
    SIGN_IN,

    /** Prompts the user to configure required plugin parameters (`SETUP_REQUIRED`). */
    CONFIGURE_VARS,
}

@Immutable
data class PluginUiError(
    val message: String,
    val remediation: PluginErrorRemediation? = null,
)

/**
 * Classifies a [Throwable] (or its causal chain) into a [PluginErrorRemediation] so Home,
 * Search, Detail, and Now Playing error states can offer one-tap sign-in or parameter setup.
 */
internal fun resolvePluginErrorRemediation(error: Throwable?): PluginErrorRemediation? {
    val pluginError = error?.findCause<PluginSourceException>() ?: return null
    return resolvePluginErrorRemediation(pluginError.code)
}

/**
 * Classifies a structured [PluginErrorCode] directly into an actionable [PluginErrorRemediation].
 */
internal fun resolvePluginErrorRemediation(code: PluginErrorCode?): PluginErrorRemediation? = when (code) {
    PluginErrorCode.AUTH_REQUIRED,
    PluginErrorCode.AUTH_EXPIRED,
    PluginErrorCode.VERIFICATION_REQUIRED,
    PluginErrorCode.STREAM_PROTECTION_REQUIRED,
    -> PluginErrorRemediation.SIGN_IN

    PluginErrorCode.SETUP_REQUIRED -> PluginErrorRemediation.CONFIGURE_VARS

    else -> null
}

internal fun isPluginSetupFailure(error: Throwable?): Boolean =
    resolvePluginErrorRemediation(error) == PluginErrorRemediation.CONFIGURE_VARS

internal fun PluginErrorRemediation.toInitialAuthTab(): PluginAuthTab? = when (this) {
    PluginErrorRemediation.SIGN_IN -> null
    PluginErrorRemediation.CONFIGURE_VARS -> PluginAuthTab.VARIABLES
}

/**
 * Resolves the preferred [PluginAuthTab] for a playback/runtime [PluginErrorCode].
 * Verification and stream-protection failures prefer the isolated WebView tab when available.
 */
internal fun PluginErrorCode?.toPreferredAuthTab(): PluginAuthTab? = when (this) {
    PluginErrorCode.VERIFICATION_REQUIRED,
    PluginErrorCode.STREAM_PROTECTION_REQUIRED,
    -> PluginAuthTab.WEB

    PluginErrorCode.SETUP_REQUIRED -> PluginAuthTab.VARIABLES

    else -> null
}

/**
 * Returns the localized action button label for an actionable [PluginErrorCode], or `null` when
 * no auth/configuration remediation applies.
 */
@StringRes
internal fun PluginErrorCode?.toRemediationActionLabelRes(): Int? = when (this) {
    PluginErrorCode.AUTH_REQUIRED,
    PluginErrorCode.AUTH_EXPIRED,
    -> R.string.plugin_error_action_sign_in

    PluginErrorCode.VERIFICATION_REQUIRED,
    PluginErrorCode.STREAM_PROTECTION_REQUIRED,
    -> R.string.plugin_error_action_verify

    PluginErrorCode.SETUP_REQUIRED -> R.string.plugin_error_action_configure

    else -> null
}
