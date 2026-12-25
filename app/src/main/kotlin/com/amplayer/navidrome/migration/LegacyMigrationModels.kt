package com.amplayer.navidrome.migration

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.ServerId
import java.security.MessageDigest
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf

const val NAVIDROME_PACKAGE_ID: String = "weilox.navidrome"

/**
 * Deterministic mapping from legacy native Subsonic [ServerId] values to multi-instance
 * `weilox.navidrome` plugin instance IDs (`plugin:weilox.navidrome@<instanceId>`).
 */
object LegacyMigrationIdMapper {
    private const val HASH_PREFIX = "mig_"
    private const val HASH_HEX_LENGTH = 16

    /**
     * Produces a valid, deterministic plugin `instanceId` (`^[A-Za-z0-9][A-Za-z0-9._-]{0,31}$`):
     * retains [oldServerId] verbatim when already valid, otherwise emits
     * `mig_<first16HexOfSha256(oldServerId.value)>`.
     */
    fun deterministicInstanceId(oldServerId: ServerId): String {
        val raw = oldServerId.value
        val trimmed = raw.trim()
        if (trimmed == raw && ServerId.isValidPluginInstanceId(trimmed)) {
            return trimmed
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
        val hex = buildString(HASH_HEX_LENGTH) {
            for (i in 0 until HASH_HEX_LENGTH / 2) {
                val byteVal = digest[i].toInt() and 0xFF
                append(HEX_CHARS[byteVal ushr 4])
                append(HEX_CHARS[byteVal and 0x0F])
            }
        }
        return "$HASH_PREFIX$hex"
    }

    fun targetServerId(
        oldServerId: ServerId,
        packageId: String = NAVIDROME_PACKAGE_ID,
    ): ServerId = ServerId.forPluginInstance(
        packageId = packageId,
        instanceId = deterministicInstanceId(oldServerId),
    )

    fun targetScopeKey(
        oldServerId: ServerId,
        packageId: String = NAVIDROME_PACKAGE_ID,
    ): String = requireNotNull(targetServerId(oldServerId, packageId).pluginScopeKeyOrNull)

    private const val HEX_CHARS = "0123456789abcdef"
}

enum class LegacyMigrationCandidateStatus {
    READY,
    PLUGIN_REQUIRED,
    MIGRATING,
    FAILED,
}

enum class LegacyMigrationStage {
    PRECHECK,
    CREDENTIAL_READ,
    PLUGIN_INSTANCE,
    TOFU_PINS,
    DATABASE_REMAP,
    OFFLINE_FILES,
    LEGACY_CLEANUP,
}

@Immutable
data class LegacyMigrationCandidate(
    val oldServerId: ServerId,
    val targetServerId: ServerId,
    val name: String,
    val primaryUrl: String,
    val endpointCount: Int,
    val username: String,
    val authMode: AuthMode,
    val isActive: Boolean,
    val hasPinnedCertificate: Boolean,
    val status: LegacyMigrationCandidateStatus,
    val errorMessage: String? = null,
)

@Immutable
data class LegacyMigrationUiState(
    val isNavidromePluginInstalled: Boolean = false,
    val installedNavidromeVersion: String? = null,
    val candidates: ImmutableList<LegacyMigrationCandidate> = persistentListOf(),
    val pendingOfflineRelocationCount: Int = 0,
    val inProgressServerIds: ImmutableSet<ServerId> = persistentSetOf(),
) {
    val hasPendingLegacyServers: Boolean
        get() = candidates.isNotEmpty()

    val canMigrateAll: Boolean
        get() = isNavidromePluginInstalled && candidates.isNotEmpty() && inProgressServerIds.isEmpty()
}

sealed interface LegacyMigrationOutcome {
    data class Migrated(
        val oldServerId: ServerId,
        val newServerId: ServerId,
        val reusedExistingInstance: Boolean,
        val relocatedOfflineFileCount: Int,
    ) : LegacyMigrationOutcome

    data class PluginNotInstalled(
        val oldServerId: ServerId,
        val requiredPackageId: String = NAVIDROME_PACKAGE_ID,
    ) : LegacyMigrationOutcome

    data class ServerNotFound(
        val oldServerId: ServerId,
    ) : LegacyMigrationOutcome

    data class Failed(
        val oldServerId: ServerId,
        val stage: LegacyMigrationStage,
        val reason: String,
    ) : LegacyMigrationOutcome
}
