package com.amplayer.navidrome.ui.server

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.local.LocalFolderManifestCodec

/**
 * Name shown for a music source in the current UI language.
 *
 * Local folder libraries persist an auto-generated name derived from their folder manifest
 * ([LocalFolderManifestCodec.deriveServerName]); that name is rendered through localized
 * resources so it follows the app language. Any other stored name is user data and is shown as is.
 */
internal fun ServerConfig.displayName(resources: Resources): String {
    if (!isLocalFolder || !LocalFolderManifestCodec.isAutoDerivedServerName(name, primaryUrl)) return name
    val entries = LocalFolderManifestCodec.decode(primaryUrl)
    return when (entries.size) {
        0 -> resources.getString(R.string.local_library_default_name)
        1 -> resources.getString(R.string.local_library_single_folder_name, entries.first().displayName)
        else -> resources.getQuantityString(R.plurals.local_library_multi_folder_name, entries.size, entries.size)
    }
}

/** Composable form of [displayName]; re-reads resources when the app language changes. */
@Composable
@ReadOnlyComposable
internal fun ServerConfig.displayName(): String {
    LocalConfiguration.current
    return displayName(LocalContext.current.resources)
}

/**
 * Single-letter avatar for a source. Local folder libraries carry a fixed internal username, so
 * their initial comes from the localized local library name; other sources use the account name,
 * then the source name.
 */
@Composable
@ReadOnlyComposable
internal fun ServerConfig.avatarInitial(): String {
    LocalConfiguration.current
    val source = if (isLocalFolder) {
        LocalContext.current.resources.getString(R.string.local_library_default_name)
    } else {
        username.ifBlank { name }
    }
    return source.take(1).uppercase().ifBlank { "A" }
}

/**
 * Summary of a local folder manifest for source rows: the single folder path, or the folder count
 * with a preview of folder names.
 */
internal fun localFolderSummary(resources: Resources, rawPrimaryUrl: String): String {
    val entries = LocalFolderManifestCodec.decode(rawPrimaryUrl)
    if (entries.isEmpty()) return resources.getString(R.string.local_folders_none)
    if (entries.size == 1) {
        val only = entries.first()
        val path = LocalFolderManifestCodec.formatSingleFolderPath(only.uri)
        return if (only.enabled) path else resources.getString(R.string.local_folder_path_disabled, path)
    }
    val enabled = entries.filter { it.enabled }
    val previewNames = enabled.ifEmpty { entries }
        .take(2)
        .joinToString(resources.getString(R.string.local_folder_name_separator)) { it.displayName }
    return if (enabled.size == entries.size) {
        resources.getQuantityString(R.plurals.local_folders_summary, entries.size, entries.size, previewNames)
    } else {
        resources.getString(R.string.local_folders_partial_summary, enabled.size, entries.size, previewNames)
    }
}

@Composable
@ReadOnlyComposable
internal fun localFolderSummary(rawPrimaryUrl: String): String {
    LocalConfiguration.current
    return localFolderSummary(LocalContext.current.resources, rawPrimaryUrl)
}
