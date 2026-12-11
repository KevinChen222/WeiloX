package com.amplayer.navidrome.core.source

import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.serialization.Serializable

/**
 * Input control kind for a plugin-declared [PluginUserVariableSpec].
 * Underlying persisted values remain strings across all types (`"true"`/`"false"` for [BOOLEAN]).
 */
@Serializable
enum class PluginVariableType(val wireKey: String) {
    TEXT("text"),
    PASSWORD("password"),
    BOOLEAN("boolean"),
    SELECT("select"),
    ;

    companion object {
        fun fromWireKey(raw: String?): PluginVariableType? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "text", "string" -> TEXT
                "password", "secret" -> PASSWORD
                "boolean", "bool", "switch", "toggle" -> BOOLEAN
                "select", "enum", "choice", "options" -> SELECT
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }
    }
}

/**
 * Single selectable option for a [PluginVariableType.SELECT] user variable.
 */
@Serializable
data class PluginVariableOption(
    val value: String,
    val label: String,
) {
    init {
        require(label.isNotBlank()) { "PluginVariableOption label must not be blank" }
    }
}

/**
 * Single configurable user variable declared by a plugin (e.g., manual cookie, token, toggle, or enum choice).
 */
data class PluginUserVariableSpec(
    val key: String,
    val name: String,
    val hint: String? = null,
    val secret: Boolean = false,
    val type: PluginVariableType = if (secret) PluginVariableType.PASSWORD else PluginVariableType.TEXT,
    val options: List<PluginVariableOption> = emptyList(),
    val helpUrl: String? = null,
) {
    init {
        require(key.isNotBlank()) { "PluginUserVariableSpec key must not be blank" }
        require(name.isNotBlank()) { "PluginUserVariableSpec name must not be blank" }
    }

    /**
     * Normalized control type for UI rendering:
     * - `secret = true` always enforces [PluginVariableType.PASSWORD].
     * - `SELECT` with empty [options] gracefully falls back to [PluginVariableType.TEXT].
     */
    val effectiveType: PluginVariableType
        get() = when {
            secret -> PluginVariableType.PASSWORD
            type == PluginVariableType.SELECT && options.isEmpty() -> PluginVariableType.TEXT
            else -> type
        }

    /** True when the variable carries sensitive input that must be masked in UI and logs. */
    val isSecret: Boolean
        get() = secret || effectiveType == PluginVariableType.PASSWORD

    /** Validated HTTPS-only helper URL, or `null` if blank or non-HTTPS. */
    val safeHelpUrl: String?
        get() = helpUrl?.trim()?.takeIf { url ->
            url.startsWith("https://", ignoreCase = true) && url.length > "https://".length
        }
}

/**
 * Generic descriptor for isolated WebView cookie capture (`webAuth`).
 */
data class PluginWebAuthSpec(
    val loginUrl: String,
    val userAgent: String? = null,
    val cookieDomains: ImmutableList<String> = persistentListOf(),
    val requiredCookies: ImmutableList<String> = persistentListOf(),
    val captureCookies: ImmutableList<String> = persistentListOf(),
    val targetCookieVariable: String? = null,
    val hint: String? = null,
) {
    init {
        require(loginUrl.isNotBlank()) { "PluginWebAuthSpec loginUrl must not be blank" }
    }
}

/**
 * Generic descriptor for plugin-driven QR code login polling (`qrAuth`).
 */
data class PluginQrAuthSpec(
    val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    val hint: String? = null,
) {
    init {
        require(pollIntervalMs >= MIN_POLL_INTERVAL_MS) {
            "PluginQrAuthSpec pollIntervalMs ($pollIntervalMs) must be >= $MIN_POLL_INTERVAL_MS"
        }
    }

    companion object {
        const val MIN_POLL_INTERVAL_MS: Long = 500L
        const val DEFAULT_POLL_INTERVAL_MS: Long = 2_000L
    }
}

/**
 * Three-state generic authentication specification declared by a plugin:
 * 1. Native `userVariables` key/value form
 * 2. Isolated WebView cookie extraction (`webAuth`)
 * 3. QR code creation + polling (`qrAuth`)
 */
data class PluginAuthSpec(
    val userVariables: ImmutableList<PluginUserVariableSpec> = persistentListOf(),
    val webAuth: PluginWebAuthSpec? = null,
    val qrAuth: PluginQrAuthSpec? = null,
    val supportsAuthStatus: Boolean = false,
    val supportsLogout: Boolean = false,
) {
    val hasUserVariables: Boolean get() = userVariables.isNotEmpty()
    val hasWebAuth: Boolean get() = webAuth != null
    val hasQrAuth: Boolean get() = qrAuth != null
    val hasAnyAuthMethod: Boolean get() = hasUserVariables || hasWebAuth || hasQrAuth
}

/**
 * Display metadata for the currently signed-in plugin account (never contains secrets or cookies).
 */
data class PluginAccountInfo(
    val id: String? = null,
    val nickname: String? = null,
    val avatarUrl: String? = null,
    val vipLabel: String? = null,
)

/**
 * Current authentication snapshot reported for a plugin.
 */
data class PluginAuthState(
    val loggedIn: Boolean = false,
    val account: PluginAccountInfo? = null,
    val message: String? = null,
    val updatedAtMs: Long = 0L,
)

/**
 * Active QR login session created by a plugin's `qrAuth.createQr()` hook.
 */
data class PluginQrSession(
    val key: String,
    val qrUrl: String,
    val expiresInSec: Int? = null,
) {
    init {
        require(key.isNotBlank()) { "PluginQrSession key must not be blank" }
        require(qrUrl.isNotBlank()) { "PluginQrSession qrUrl must not be blank" }
    }
}

/**
 * Normalized lifecycle state returned by `qrAuth.pollQr(key)`.
 */
enum class PluginQrStatus {
    WAITING,
    SCANNED,
    EXPIRED,
    AUTHORIZED,
    ERROR,
}

/**
 * Result of a single QR poll step. When [status] is [PluginQrStatus.AUTHORIZED], the runtime
 * persists returned cookies/userVariables into Keystore-encrypted storage automatically.
 */
data class PluginQrPollResult(
    val status: PluginQrStatus,
    val message: String? = null,
    val account: PluginAccountInfo? = null,
)

/**
 * Typed error codes surfaced by plugin runtime operations so UI layers can respond cleanly
 * (e.g., offering one-tap re-authentication on [AUTH_REQUIRED] / [AUTH_EXPIRED]).
 */
enum class PluginErrorCode {
    AUTH_REQUIRED,
    AUTH_EXPIRED,
    SETUP_REQUIRED,
    RATE_LIMITED,
    UNAVAILABLE,
    UNSUPPORTED,
    NETWORK,
    TIMEOUT,
    INVALID_RESPONSE,
    SCRIPT_ERROR,
    ;

    companion object {
        fun fromWireKey(raw: String?): PluginErrorCode? {
            val cleaned = raw?.trim()?.uppercase(Locale.ROOT)?.replace('-', '_')
                ?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "ERR_SETUP", "SETUP", "CONFIG_REQUIRED", "SETTINGS_REQUIRED" -> SETUP_REQUIRED
                else -> entries.firstOrNull { it.name == cleaned }
            }
        }
    }
}

/**
 * Structured exception carrying a normalized [PluginErrorCode] across module boundaries.
 */
class PluginSourceException(
    val code: PluginErrorCode,
    override val message: String? = null,
    override val cause: Throwable? = null,
) : RuntimeException(message ?: code.name, cause)
