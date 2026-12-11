package com.amplayer.navidrome.ui.plugin

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.util.findCause

/**
 * Actionable remediation target derived from a structured [PluginSourceException].
 */
@Immutable
enum class PluginErrorRemediation {
    /** Prompts the user to sign in (`AUTH_REQUIRED` / `AUTH_EXPIRED`) via [PluginAuthSheet]. */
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
 * Search, and Detail error states can offer one-tap sign-in or parameter configuration.
 */
internal fun resolvePluginErrorRemediation(error: Throwable?): PluginErrorRemediation? {
    val pluginError = error?.findCause<PluginSourceException>() ?: return null
    return when (pluginError.code) {
        PluginErrorCode.AUTH_REQUIRED,
        PluginErrorCode.AUTH_EXPIRED,
        -> PluginErrorRemediation.SIGN_IN

        PluginErrorCode.SETUP_REQUIRED -> PluginErrorRemediation.CONFIGURE_VARS

        else -> null
    }
}

internal fun isPluginSetupFailure(error: Throwable?): Boolean =
    resolvePluginErrorRemediation(error) == PluginErrorRemediation.CONFIGURE_VARS

internal fun PluginErrorRemediation.toInitialAuthTab(): PluginAuthTab? = when (this) {
    PluginErrorRemediation.SIGN_IN -> null
    PluginErrorRemediation.CONFIGURE_VARS -> PluginAuthTab.VARIABLES
}
