package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.ui.LibraryBrowseViewModel.PluginSessionAuthKey
import java.util.Locale

internal object PluginContentRefreshPolicy {

    fun normalizeContentSha256(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)

    fun hasContentDigestChanged(
        previousSha256: String?,
        nextSha256: String?,
    ): Boolean {
        val nextNormalized = normalizeContentSha256(nextSha256) ?: return false
        val previousNormalized = normalizeContentSha256(previousSha256)
        return previousNormalized != nextNormalized
    }

    fun shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
        previous: PluginSessionAuthKey?,
        next: PluginSessionAuthKey,
    ): Boolean {
        if (previous == null || previous.serverId != next.serverId) return false
        if (!next.sourceReady) return false
        val capabilitiesChanged = previous.capabilities != next.capabilities
        val versionChanged = previous.sourceReady &&
            previous.pluginVersion != null &&
            next.pluginVersion != null &&
            previous.pluginVersion != next.pluginVersion
        val contentDigestChanged = previous.sourceReady &&
            hasContentDigestChanged(previous.contentSha256, next.contentSha256)
        val updatedAtChanged = previous.sourceReady &&
            previous.pluginUpdatedAtEpochMs != null &&
            next.pluginUpdatedAtEpochMs != null &&
            previous.pluginUpdatedAtEpochMs != next.pluginUpdatedAtEpochMs
        return capabilitiesChanged || versionChanged || contentDigestChanged || updatedAtChanged
    }
}
