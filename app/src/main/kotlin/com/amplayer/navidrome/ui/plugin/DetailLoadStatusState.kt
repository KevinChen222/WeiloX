package com.amplayer.navidrome.ui.plugin

import androidx.compose.runtime.Immutable

/**
 * Shared route loading, error, retry, and plugin auth remediation state for detail screens.
 */
@Immutable
data class DetailLoadStatusState(
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val errorRemediation: PluginErrorRemediation? = null,
    val onRetry: (() -> Unit)? = null,
    val onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
)
