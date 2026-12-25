package com.amplayer.navidrome.backup

import androidx.compose.runtime.Immutable

/**
 * Structured outcome returned by [BackupTransfer.restore], reporting restored section counts as
 * well as legacy `SUBSONIC` servers migrated directly into `weilox.navidrome` instances or
 * deferred when the Navidrome plugin package is not installed.
 */
@Immutable
data class BackupRestoreSummary(
    val restoredSchemaVersion: Int = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
    val restoredLocalFolderCount: Int = 0,
    val restoredPluginCount: Int = 0,
    val restoredPluginInstanceConfigCount: Int = 0,
    val restoredListeningEventCount: Int = 0,
    val migratedLegacySubsonicServerCount: Int = 0,
    val migratedLegacySubsonicServerNames: List<String> = emptyList(),
    val deferredLegacySubsonicServerCount: Int = 0,
    val deferredLegacySubsonicServerNames: List<String> = emptyList(),
) {
    val hasDeferredLegacySubsonicServers: Boolean
        get() = deferredLegacySubsonicServerCount > 0
}
