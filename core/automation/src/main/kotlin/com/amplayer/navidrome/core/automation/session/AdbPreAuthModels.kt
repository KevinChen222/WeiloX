package com.amplayer.navidrome.core.automation.session

import com.amplayer.navidrome.core.automation.protocol.AUTOMATION_PROTOCOL_VERSION
import java.util.Locale
import kotlin.math.abs
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * High-privilege scopes that can never be granted via persistent ADB pre-authorization.
 */
val PREAUTH_FORBIDDEN_SCOPES: Set<AdbAutomationScope> = setOf(
    AdbAutomationScope.PLAYLIST_WRITE,
    AdbAutomationScope.PLAYLIST_NAV,
    AdbAutomationScope.MCP_LOOPBACK,
    AdbAutomationScope.PLUGIN_TEST_PLAYBACK,
)

private const val MILLIS_PER_DAY: Long = 24L * 60L * 60_000L

/**
 * Wall-clock expiry presets controlling how long an ADB auto-start pre-authorization remains valid.
 */
@Serializable
enum class PreAuthExpiryPreset(
    val wireName: String,
    val durationMs: Long?,
) {
    @SerialName("1d")
    ONE_DAY(wireName = "1d", durationMs = 1L * MILLIS_PER_DAY),

    @SerialName("7d")
    SEVEN_DAYS(wireName = "7d", durationMs = 7L * MILLIS_PER_DAY),

    @SerialName("30d")
    THIRTY_DAYS(wireName = "30d", durationMs = 30L * MILLIS_PER_DAY),

    @SerialName("permanent")
    PERMANENT(wireName = "permanent", durationMs = null),
    ;

    fun computeExpiresAtEpochMs(nowEpochMs: Long): Long? =
        durationMs?.let { duration -> nowEpochMs + duration }

    companion object {
        private val byWireName: Map<String, PreAuthExpiryPreset> =
            entries.associateBy { it.wireName }

        fun fromWireName(raw: String): PreAuthExpiryPreset? =
            byWireName[raw.trim().lowercase(Locale.ROOT)]
    }
}

/**
 * Allowed per-session duration presets (in minutes) for ADB-started automation sessions.
 */
@Serializable
enum class PreAuthDurationPreset(val minutes: Int) {
    MIN_15(15),
    MIN_30(30),
    MIN_60(60),
    MIN_120(120),
    ;

    companion object {
        val ALLOWED_MINUTES: Set<Int> = entries.map { it.minutes }.toSet()

        fun clampMinutes(minutes: Int): Int {
            if (minutes in ALLOWED_MINUTES) return minutes
            return entries.minBy { preset -> abs(preset.minutes - minutes) }.minutes
        }

        fun fromMinutesOrDefault(minutes: Int): PreAuthDurationPreset =
            entries.firstOrNull { it.minutes == minutes } ?: MIN_30
    }
}

/**
 * Persisted user pre-authorization configuration stored in `noBackupFilesDir`.
 *
 * Contains non-secret authorization bounds only; live session tokens and active session state
 * remain strictly in memory inside [AdbAutomationSessionManager].
 */
@Serializable
data class AdbPreAuthConfig(
    val enabled: Boolean = false,
    val sessionDurationMinutes: Int = DEFAULT_SESSION_DURATION_MINUTES,
    val expiryPreset: PreAuthExpiryPreset = PreAuthExpiryPreset.SEVEN_DAYS,
    val expiresAtEpochMs: Long? = null,
    val allowAutoRenew: Boolean = false,
    val allowedScopes: Set<String> = DEFAULT_ALLOWED_SCOPES,
    val allowedPluginIds: Set<String> = emptySet(),
    val allowedPluginTestIds: Set<String> = emptySet(),
    val allowedPlaylistReadAccounts: Set<String> = emptySet(),
) {
    /**
     * Enforces non-negotiable pre-authorization bounds regardless of persisted disk contents:
     * strips [PREAUTH_FORBIDDEN_SCOPES] and unknown scopes, clamps [sessionDurationMinutes]
     * to `{15, 30, 60, 120}`, normalizes allowlists, and clears expiry for [PreAuthExpiryPreset.PERMANENT].
     */
    fun sanitized(): AdbPreAuthConfig {
        val cleanScopes = allowedScopes.asSequence()
            .mapNotNull { AdbAutomationScope.fromWireName(it) }
            .filterNot { it in PREAUTH_FORBIDDEN_SCOPES }
            .map { it.wireName }
            .sorted()
            .toCollection(LinkedHashSet())

        val cleanPlugins = allowedPluginIds.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .sorted()
            .toCollection(LinkedHashSet())

        val cleanPluginTestIds = allowedPluginTestIds.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .sorted()
            .toCollection(LinkedHashSet())

        val cleanPlaylistReadAccounts = allowedPlaylistReadAccounts.asSequence()
            .mapNotNull { parsePlaylistReadAccountKey(it) }
            .map { formatPlaylistReadAccountKey(it.serverId, it.accountRef) }
            .sorted()
            .toCollection(LinkedHashSet())

        val cleanExpiresAt = when {
            expiryPreset == PreAuthExpiryPreset.PERMANENT -> null
            expiresAtEpochMs != null && expiresAtEpochMs > 0L -> expiresAtEpochMs
            else -> null
        }

        return copy(
            sessionDurationMinutes = PreAuthDurationPreset.clampMinutes(sessionDurationMinutes),
            expiresAtEpochMs = cleanExpiresAt,
            allowedScopes = cleanScopes,
            allowedPluginIds = cleanPlugins,
            allowedPluginTestIds = cleanPluginTestIds,
            allowedPlaylistReadAccounts = cleanPlaylistReadAccounts,
        )
    }

    fun resolvedAllowedScopes(): Set<AdbAutomationScope> =
        sanitized().allowedScopes.mapNotNull { AdbAutomationScope.fromWireName(it) }.toSet()

    fun isExpired(nowEpochMs: Long): Boolean {
        if (expiryPreset == PreAuthExpiryPreset.PERMANENT) return false
        val deadline = expiresAtEpochMs ?: return true
        return nowEpochMs >= deadline
    }

    fun isEffective(nowEpochMs: Long): Boolean = enabled && !isExpired(nowEpochMs)

    companion object {
        const val DEFAULT_SESSION_DURATION_MINUTES: Int = 30

        val DEFAULT_ALLOWED_SCOPES: Set<String> = linkedSetOf(
            AdbAutomationScope.UI_READ_NAV.wireName,
            AdbAutomationScope.DIAGNOSTICS.wireName,
            AdbAutomationScope.SCREENSHOTS.wireName,
        )

        val FORBIDDEN_SCOPES: Set<AdbAutomationScope> = PREAUTH_FORBIDDEN_SCOPES
    }
}

fun formatPlaylistReadAccountKey(serverId: String, accountRef: String): String {
    val cleanServer = serverId.trim()
    val cleanAccount = accountRef.trim()
    require(cleanServer.isNotEmpty() && '|' !in cleanServer) {
        "serverId must be non-blank and must not contain '|'"
    }
    require(cleanAccount.isNotEmpty() && '|' !in cleanAccount) {
        "accountRef must be non-blank and must not contain '|'"
    }
    return "$cleanServer|$cleanAccount"
}

fun parsePlaylistReadAccountKey(raw: String): PlaylistScopeGrantKey? {
    val trimmed = raw.trim()
    val separator = trimmed.indexOf('|')
    if (separator <= 0 || separator >= trimmed.lastIndex) return null
    val serverId = trimmed.substring(0, separator).trim()
    val accountRef = trimmed.substring(separator + 1).trim()
    if (serverId.isEmpty() || accountRef.isEmpty() || '|' in accountRef) return null
    return PlaylistScopeGrantKey(serverId = serverId, accountRef = accountRef)
}

/**
 * Redacted status payload describing both the live in-memory session and pre-authorization bounds.
 * Contains zero user data, zero raw plugin IDs, and zero bearer secrets.
 */
@Serializable
data class AdbSessionStatusSnapshot(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val sessionActive: Boolean,
    val sessionId: String? = null,
    val remainingDurationMs: Long = 0L,
    val grantedScopes: List<String> = emptyList(),
    val preAuthEnabled: Boolean,
    val preAuthEffective: Boolean,
    val preAuthExpired: Boolean,
    val preAuthExpiryPreset: PreAuthExpiryPreset,
    val preAuthExpiresAtEpochMs: Long? = null,
    val allowAutoRenew: Boolean,
    val sessionDurationMinutes: Int,
    val allowedScopes: List<String>,
    val allowedPluginIdsCount: Int,
    val allowedPluginTestIdsCount: Int = 0,
    val allowedPlaylistReadAccountsCount: Int = 0,
    val isForeground: Boolean = false,
    val isKeyguardLocked: Boolean = false,
    val isInteractive: Boolean = true,
)

/**
 * Outcome of an ADB session lifecycle control operation (`start_session`, `renew_session`, `stop_session`).
 */
sealed interface AdbSessionControlResult {
    data class Success(
        val status: AdbSessionStatusSnapshot,
        val message: String,
    ) : AdbSessionControlResult

    data class Denied(
        val errorCode: String,
        val message: String,
        val statusCode: Int = HTTP_FORBIDDEN,
    ) : AdbSessionControlResult

    companion object {
        const val HTTP_BAD_REQUEST: Int = 400
        const val HTTP_FORBIDDEN: Int = 403
    }
}
