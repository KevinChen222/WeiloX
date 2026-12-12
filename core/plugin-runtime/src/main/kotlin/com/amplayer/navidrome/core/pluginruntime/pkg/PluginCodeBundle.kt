package com.amplayer.navidrome.core.pluginruntime.pkg

/**
 * Executable payload for an installed plugin: either a classic single-file CommonJS `.js` script
 * (`packageModules` empty) or a multi-file modular `.zip` / `.wlxplugin` package.
 */
data class PluginCodeBundle(
    val entryCode: String,
    val entryModulePath: String? = null,
    val packageModules: Map<String, String> = emptyMap(),
    val packageLocalesJson: String? = null,
) {
    val isPackage: Boolean
        get() = packageModules.isNotEmpty() && !entryModulePath.isNullOrBlank()
}
