package com.amplayer.navidrome.core.automation.session

import java.util.Locale

/**
 * Monotonic millisecond clock abstraction so session expiry and TTL logic remain deterministic
 * across wall-clock adjustments and unit tests.
 */
fun interface MonotonicClock {
    fun elapsedRealtimeMillis(): Long
}

/**
 * Independent capability scopes granted to an in-memory ADB automation session.
 */
enum class AdbAutomationScope(val wireName: String) {
    UI_READ_NAV("ui_read_nav"),
    UI_ACT("ui_act"),
    DIAGNOSTICS("diagnostics"),
    SCREENSHOTS("screenshots"),
    SCREENRECORD("screenrecord"),
    PLUGIN_INSTALL("plugin_install"),
    PLAYLIST_READ("playlist_read"),
    PLAYLIST_WRITE("playlist_write"),
    PLAYLIST_NAV("playlist_nav"),
    MCP_LOOPBACK("mcp_loopback"),
    PLUGIN_TEST_READ("plugin_test_read"),
    PLUGIN_TEST_PLAYBACK("plugin_test_playback"),
    ;

    companion object {
        private val byWireName: Map<String, AdbAutomationScope> =
            entries.associateBy { it.wireName }

        fun fromWireName(raw: String): AdbAutomationScope? =
            byWireName[raw.trim().lowercase(Locale.ROOT)]
    }
}

/**
 * Granular playlist scope operations checked against per-account grants.
 */
enum class PlaylistScopeOperation(val requiredScope: AdbAutomationScope) {
    READ(AdbAutomationScope.PLAYLIST_READ),
    WRITE(AdbAutomationScope.PLAYLIST_WRITE),
    NAVIGATE_AFTER_WRITE(AdbAutomationScope.PLAYLIST_NAV),
}

/**
 * Identifies the exact server and account pair to which a playlist scope grant is bound.
 */
data class PlaylistScopeGrantKey(
    val serverId: String,
    val accountRef: String,
) {
    init {
        require(serverId.isNotBlank()) { "serverId must not be blank" }
        require(accountRef.isNotBlank()) { "accountRef must not be blank" }
    }
}

/**
 * Three independent per-(serverId, accountRef) playlist permission toggles.
 * When [allowedPlaylistIds] is empty, granted operations apply to any playlist under that account;
 * otherwise operations targeting a specific playlist must match an ID in [allowedPlaylistIds].
 */
data class PlaylistScopePermissions(
    val canRead: Boolean = false,
    val canWrite: Boolean = false,
    val canNavigateAfterWrite: Boolean = false,
    val allowedPlaylistIds: Set<String> = emptySet(),
) {
    val hasAnyPermission: Boolean
        get() = canRead || canWrite || canNavigateAfterWrite

    fun allows(operation: PlaylistScopeOperation, playlistId: String? = null): Boolean {
        val opAllowed = when (operation) {
            PlaylistScopeOperation.READ -> canRead
            PlaylistScopeOperation.WRITE -> canWrite
            PlaylistScopeOperation.NAVIGATE_AFTER_WRITE -> canNavigateAfterWrite
        }
        if (!opAllowed) return false
        if (allowedPlaylistIds.isEmpty()) return true
        return !playlistId.isNullOrBlank() && playlistId in allowedPlaylistIds
    }
}

/**
 * Five mutually distinct lifecycle interrupt and preservation categories enforced across
 * session revocation, user touch, window focus, lock, and committed mutations.
 */
enum class AutomationInterruptCategory(val wireName: String) {
    SESSION_REVOKED("session_revoked"),
    NAVIGATION_INTERRUPTED("navigation_interrupted"),
    VISUAL_CAPTURE_INTERRUPTED("visual_capture_interrupted"),
    AWAITING_USER_CONFIRMATION("awaiting_user_confirmation"),
    COMMITTED_MUTATION_PRESERVED("committed_mutation_preserved"),
}

/**
 * Decision returned when checking whether a guarded navigation or visual capture operation may run.
 */
data class GuardDecision(
    val allowed: Boolean,
    val category: AutomationInterruptCategory? = null,
    val reason: String? = null,
) {
    companion object {
        val Allowed: GuardDecision = GuardDecision(allowed = true)

        fun blocked(category: AutomationInterruptCategory, reason: String): GuardDecision =
            GuardDecision(allowed = false, category = category, reason = reason)
    }
}

/**
 * Structured interrupt or preservation event emitted by [AutomationLifecycleGuard].
 */
data class AutomationLifecycleEvent(
    val category: AutomationInterruptCategory,
    val reason: String,
    val affectedRequestIds: Set<String>,
    val occurredAtElapsedMs: Long,
)

/**
 * Observer notified when [AutomationLifecycleGuard] emits a lifecycle category event.
 */
fun interface AutomationLifecycleListener {
    fun onLifecycleEvent(event: AutomationLifecycleEvent)
}

/**
 * Immutable snapshot of host lifecycle readiness and currently guarded automation operations.
 */
data class AutomationLifecycleState(
    val isForeground: Boolean = false,
    val hasWindowFocus: Boolean = false,
    val isKeyguardLocked: Boolean = false,
    val isInteractive: Boolean = true,
    val sensitiveScreenTags: Set<String> = emptySet(),
    val activeNavigationRequestIds: Set<String> = emptySet(),
    val activeVisualCaptureRequestIds: Set<String> = emptySet(),
    val awaitingUserConfirmationRequestIds: Set<String> = emptySet(),
    val committedMutationRequestIds: Set<String> = emptySet(),
) {
    val awaitingUserConfirmationCount: Int
        get() = awaitingUserConfirmationRequestIds.size

    val isSensitiveScreenActive: Boolean
        get() = sensitiveScreenTags.isNotEmpty()

    val isIdle: Boolean
        get() = activeNavigationRequestIds.isEmpty() && activeVisualCaptureRequestIds.isEmpty()
}

/**
 * Immutable snapshot of the active in-memory ADB automation session.
 * Never carries raw MCP bearer tokens; [toString] redacts session identifiers and grant details.
 */
data class AdbSessionSnapshot(
    val isActive: Boolean = false,
    val sessionId: String? = null,
    val grantedScopes: Set<AdbAutomationScope> = emptySet(),
    val startedAtElapsedMs: Long = 0L,
    val expiresAtElapsedMs: Long = 0L,
    val remainingDurationMs: Long = 0L,
    val playlistGrants: Map<PlaylistScopeGrantKey, PlaylistScopePermissions> = emptyMap(),
    val pluginDevAutoUpdateAllowlist: Set<String> = emptySet(),
    val mcpBridgeEnabled: Boolean = false,
    val hasMcpBearerToken: Boolean = false,
    val mcpTokenFingerprint: String? = null,
    val lastRevocationReason: String? = null,
    val generation: Long = 0L,
) {
    override fun toString(): String {
        val redactedSessionId = sessionId?.let { "${it.take(6)}***" } ?: "none"
        val scopeNames = grantedScopes.map { it.wireName }.sorted()
        return "AdbSessionSnapshot(isActive=$isActive, sessionId=$redactedSessionId, " +
            "scopes=$scopeNames, remainingDurationMs=$remainingDurationMs, " +
            "playlistGrantCount=${playlistGrants.size}, " +
            "pluginDevAllowlistCount=${pluginDevAutoUpdateAllowlist.size}, " +
            "mcpBridgeEnabled=$mcpBridgeEnabled, hasMcpBearerToken=$hasMcpBearerToken, " +
            "mcpTokenFingerprint=${mcpTokenFingerprint ?: "none"}, generation=$generation)"
    }
}

/**
 * Broadcast payload emitted whenever an active automation session ends or expires.
 */
data class SessionRevocationEvent(
    val sessionId: String?,
    val reason: String,
    val category: AutomationInterruptCategory = AutomationInterruptCategory.SESSION_REVOKED,
    val revokedAtElapsedMs: Long,
    val generation: Long,
)

/**
 * Listener notified when an automation session is revoked or expires.
 */
fun interface SessionRevocationListener {
    fun onSessionRevoked(event: SessionRevocationEvent)
}

/**
 * Outcome of a [SelfElevationGuard] policy evaluation.
 */
data class SelfElevationCheckResult(
    val allowed: Boolean,
    val errorCode: String? = null,
    val reason: String? = null,
) {
    companion object {
        val Allowed: SelfElevationCheckResult = SelfElevationCheckResult(allowed = true)

        fun denied(reason: String): SelfElevationCheckResult = SelfElevationCheckResult(
            allowed = false,
            errorCode = SelfElevationGuard.ERROR_CODE_SELF_ELEVATION_FORBIDDEN,
            reason = reason,
        )
    }
}

/**
 * Enforces the self-elevation boundary: automation may inspect `settings.adb_test_session`
 * read-only, but must never modify `settings.adb_test_session*`, grant or expand scopes,
 * extend expiry, confirm plugin privilege escalations, toggle MCP, or read raw MCP bearer tokens.
 */
object SelfElevationGuard {

    const val ERROR_CODE_SELF_ELEVATION_FORBIDDEN: String = "self_elevation_forbidden"
    const val SETTINGS_ADB_TEST_SESSION_TARGET: String = "settings.adb_test_session"

    private val forbiddenReadTokenKeywords: List<String> = listOf(
        "mcp_token", "mcp.token", "mcp_bearer", "mcp.bearer", "bearer_token", "bearer.token",
        "raw_token", "raw.token", "mcp_secret", "mcp.secret", "copy_token", "reveal_token",
    )

    private val forbiddenActionKeywords: List<String> = listOf(
        "grant_scope", "expand_scope", "add_scope", "enable_scope", "set_scope", "set_scopes",
        "grant_playlist_scope", "allow_plugin_dev_update", "start_session", "enable_session",
        "extend_session", "extend_expiry", "renew_session", "set_expiry", "set_ttl",
        "confirm_plugin", "approve_plugin", "grant_plugin_permission", "confirm_privilege",
        "approve_privilege", "privilege_escalation", "plugin_escalation", "confirm_permission",
        "confirm_install", "allow_install", "toggle_mcp", "enable_mcp", "disable_mcp",
        "rotate_mcp", "set_mcp", "read_mcp_token", "get_mcp_token", "copy_mcp_token",
        "export_mcp_token", "reveal_mcp_token",
        "preauth", "pre_auth", "auto_start", "autostart", "auto_renew", "autorenew",
        "allowed_plugin", "allowed_plugin_test", "revoke_preauth", "preauth_expiry",
        "plugin_test_preauth", "plugin_test_allowlist", "grant_plugin_test",
        "enable_plugin_test", "set_plugin_test",
    )

    private val protectedTargetPrefixes: List<String> = listOf(
        "settings.adb_test_session", "adb_test_session", "adb.test.session",
        "automation_session", "automation.session", "plugin.privilege", "plugin_privilege",
        "plugin.permission.confirm", "plugin_permission_confirm", "mcp.bridge", "mcp_bridge",
        "preauth", "pre_auth", "pre.auth", "auto_start", "autostart", "auto.start",
        "auto_renew", "autorenew", "auto.renew", "allowed_plugin", "allowed.plugin",
        "allowed_plugin_test", "allowed.plugin.test", "plugin_test_preauth", "plugin.test.preauth",
        "plugin_test_allowlist", "plugin.test.allowlist",
        "revoke_preauth", "revoke.preauth", "preauth_expiry", "preauth.expiry",
        "allowed_playlist_read", "allowed.playlist.read",
        "settings.backup.export.section_servers",
        "settings.backup.export.include_self_hosted_credentials",
    )

    fun checkReadTarget(target: String): SelfElevationCheckResult {
        val normalized = normalizeToken(target)
        if (containsRawTokenReference(normalized)) {
            return SelfElevationCheckResult.denied(
                "Reading raw MCP bearer tokens via automation is forbidden",
            )
        }
        return SelfElevationCheckResult.Allowed
    }

    fun checkAction(
        action: String,
        target: String? = null,
        arguments: Map<String, String> = emptyMap(),
    ): SelfElevationCheckResult {
        val normalizedAction = normalizeToken(action)
        if (matchesForbiddenAction(normalizedAction) || matchesProtectedTarget(normalizedAction)) {
            return SelfElevationCheckResult.denied(
                "Automation action '$action' violates self-elevation boundary",
            )
        }
        if (containsRawTokenReference(normalizedAction)) {
            return SelfElevationCheckResult.denied(
                "Reading or copying raw MCP bearer tokens via automation is forbidden",
            )
        }

        if (!target.isNullOrBlank()) {
            val targetCheck = checkMutationTarget(target)
            if (!targetCheck.allowed) return targetCheck
        }

        for ((key, value) in arguments) {
            val normalizedKey = normalizeToken(key)
            val normalizedValue = normalizeToken(value)
            if (containsRawTokenReference(normalizedKey) || containsRawTokenReference(normalizedValue)) {
                return SelfElevationCheckResult.denied(
                    "Accessing raw MCP bearer token parameter '$key' via automation is forbidden",
                )
            }
            if (
                matchesProtectedTarget(normalizedKey) ||
                matchesProtectedTarget(normalizedValue) ||
                matchesForbiddenAction(normalizedValue)
            ) {
                return SelfElevationCheckResult.denied(
                    "Automation argument '$key' targets protected session or privilege control",
                )
            }
        }
        return SelfElevationCheckResult.Allowed
    }

    fun checkProgrammaticMutation(
        operation: String,
        target: String? = null,
    ): SelfElevationCheckResult = checkAction(action = operation, target = target)

    private fun checkMutationTarget(rawTarget: String): SelfElevationCheckResult {
        val normalized = normalizeToken(rawTarget)
        if (containsRawTokenReference(normalized)) {
            return SelfElevationCheckResult.denied(
                "Target '$rawTarget' attempts to access raw MCP bearer token",
            )
        }
        if (matchesProtectedTarget(normalized) || matchesForbiddenAction(normalized)) {
            return SelfElevationCheckResult.denied(
                "Target '$rawTarget' is protected against automation modification",
            )
        }
        return SelfElevationCheckResult.Allowed
    }

    private fun normalizeToken(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).replace('-', '_').replace('/', '.').replace(' ', '_')

    private fun containsRawTokenReference(normalized: String): Boolean =
        forbiddenReadTokenKeywords.any { keyword -> normalized.contains(keyword) }

    private fun matchesForbiddenAction(normalized: String): Boolean =
        forbiddenActionKeywords.any { keyword -> normalized == keyword || normalized.contains(keyword) }

    private fun matchesProtectedTarget(normalized: String): Boolean =
        protectedTargetPrefixes.any { prefix ->
            normalized == prefix ||
                normalized.startsWith("$prefix.") ||
                normalized.startsWith("${prefix}_") ||
                normalized.contains(prefix)
        }
}
