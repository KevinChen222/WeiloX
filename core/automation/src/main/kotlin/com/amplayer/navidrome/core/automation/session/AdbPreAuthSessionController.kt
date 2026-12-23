package com.amplayer.navidrome.core.automation.session

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates persistent non-secret pre-authorization ([AdbPreAuthStore]) with the pure
 * in-memory live session ([AdbAutomationSessionManager]) and host lifecycle readiness
 * ([AutomationLifecycleGuard]).
 */
@Singleton
class AdbPreAuthSessionController private constructor(
    private val preAuthStore: AdbPreAuthStore,
    private val sessionManager: AdbAutomationSessionManager,
    private val lifecycleGuard: AutomationLifecycleGuard,
    private val wallClockMs: () -> Long,
) {
    @Inject
    constructor(
        preAuthStore: AdbPreAuthStore,
        sessionManager: AdbAutomationSessionManager,
        lifecycleGuard: AutomationLifecycleGuard,
    ) : this(
        preAuthStore = preAuthStore,
        sessionManager = sessionManager,
        lifecycleGuard = lifecycleGuard,
        wallClockMs = { System.currentTimeMillis() },
    )

    private val pluginTestLock = Any()
    private var preAuthSessionId: String? = null
    private var preAuthPluginTestAllowlist: Set<String> = emptySet()

    init {
        sessionManager.addRevocationListener {
            synchronized(pluginTestLock) {
                preAuthSessionId = null
                preAuthPluginTestAllowlist = emptySet()
            }
        }
    }

    fun sessionStatus(): AdbSessionStatusSnapshot {
        val session = sessionManager.currentSnapshot()
        val preAuth = preAuthStore.currentConfig()
        val lifecycle = lifecycleGuard.state.value
        val now = wallClockMs()
        val preAuthExpired = preAuth.enabled && preAuth.isExpired(now)
        val preAuthEffective = preAuth.enabled && !preAuthExpired
        return AdbSessionStatusSnapshot(
            sessionActive = session.isActive,
            sessionId = if (session.isActive) session.sessionId else null,
            remainingDurationMs = session.remainingDurationMs,
            grantedScopes = session.grantedScopes.map { it.wireName }.sorted(),
            preAuthEnabled = preAuth.enabled,
            preAuthEffective = preAuthEffective,
            preAuthExpired = preAuthExpired,
            preAuthExpiryPreset = preAuth.expiryPreset,
            preAuthExpiresAtEpochMs = preAuth.expiresAtEpochMs,
            allowAutoRenew = preAuth.allowAutoRenew,
            sessionDurationMinutes = preAuth.sessionDurationMinutes,
            allowedScopes = preAuth.allowedScopes.sorted(),
            allowedPluginIdsCount = preAuth.allowedPluginIds.size,
            allowedPluginTestIdsCount = preAuth.allowedPluginTestIds.size,
            allowedPlaylistReadAccountsCount = preAuth.allowedPlaylistReadAccounts.size,
            isForeground = lifecycle.isForeground,
            isKeyguardLocked = lifecycle.isKeyguardLocked,
            isInteractive = lifecycle.isInteractive,
        )
    }

    fun startSessionViaAdb(
        requestedDurationMin: Int? = null,
        requestedScopes: Set<AdbAutomationScope>? = null,
    ): AdbSessionControlResult {
        val preAuth = preAuthStore.currentConfig()
        validatePreAuthActive(preAuth)?.let { return it }
        validateDeviceAndForeground()?.let { return it }

        val preAuthScopes = preAuth.resolvedAllowedScopes()
        val targetScopes = requestedScopes ?: preAuthScopes
        if (requestedScopes != null && requestedScopes.isEmpty()) {
            return AdbSessionControlResult.Denied(
                errorCode = AutomationErrorCodes.BAD_REQUEST,
                message = "At least one scope must be requested when scopes parameter is specified",
                statusCode = AdbSessionControlResult.HTTP_BAD_REQUEST,
            )
        }
        val forbiddenRequested = targetScopes.intersect(PREAUTH_FORBIDDEN_SCOPES)
        if (forbiddenRequested.isNotEmpty()) {
            val names = forbiddenRequested.map { it.wireName }.sorted().joinToString(",")
            return AdbSessionControlResult.Denied(
                errorCode = AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                message = "Scopes cannot be requested via ADB pre-authorization: $names",
            )
        }
        if (targetScopes.isEmpty()) {
            return AdbSessionControlResult.Denied(
                errorCode = AutomationErrorCodes.SCOPE_NOT_PREAUTHORIZED,
                message = "No pre-authorized scopes are configured",
            )
        }
        val unauthorizedScopes = targetScopes - preAuthScopes
        if (unauthorizedScopes.isNotEmpty()) {
            val names = unauthorizedScopes.map { it.wireName }.sorted().joinToString(",")
            return AdbSessionControlResult.Denied(
                errorCode = AutomationErrorCodes.SCOPE_NOT_PREAUTHORIZED,
                message = "Requested scope(s) are not pre-authorized: $names",
            )
        }

        val effectiveDurationMin = clampRequestedDuration(requestedDurationMin, preAuth.sessionDurationMinutes)
        val ttlMs = effectiveDurationMin.toLong() * MILLIS_PER_MINUTE
        val started = sessionManager.startSession(
            scopes = targetScopes,
            ttlMs = ttlMs,
            enableMcpBridge = false,
        )
        synchronized(pluginTestLock) {
            preAuthSessionId = started.sessionId
            preAuthPluginTestAllowlist = if (AdbAutomationScope.PLUGIN_TEST_READ in targetScopes) {
                preAuth.allowedPluginTestIds.toSet()
            } else {
                emptySet()
            }
        }
        syncPreAuthorizedGrantsIntoSession(preAuth, targetScopes)

        return AdbSessionControlResult.Success(
            status = sessionStatus(),
            message = "ADB automation session started for $effectiveDurationMin minute(s)",
        )
    }

    fun renewSessionViaAdb(requestedDurationMin: Int? = null): AdbSessionControlResult {
        val activeSession = sessionManager.currentSnapshot()
        if (!activeSession.isActive) {
            return AdbSessionControlResult.Denied(
                errorCode = AutomationErrorCodes.SESSION_INACTIVE,
                message = "Cannot renew because no ADB automation session is currently active",
            )
        }
        val preAuth = preAuthStore.currentConfig()
        validatePreAuthActive(preAuth)?.let { return it }
        if (!preAuth.allowAutoRenew) {
            return AdbSessionControlResult.Denied(
                errorCode = AutomationErrorCodes.AUTO_RENEW_DISABLED,
                message = "ADB session auto-renew is disabled in pre-authorization settings",
            )
        }
        validateDeviceAndForeground()?.let { return it }

        val effectiveDurationMin = clampRequestedDuration(requestedDurationMin, preAuth.sessionDurationMinutes)
        val extended = sessionManager.extendSession(effectiveDurationMin.toLong() * MILLIS_PER_MINUTE)
        if (!extended.isActive) {
            return AdbSessionControlResult.Denied(
                errorCode = AutomationErrorCodes.SESSION_INACTIVE,
                message = "ADB automation session expired before renewal completed",
            )
        }
        return AdbSessionControlResult.Success(
            status = sessionStatus(),
            message = "ADB automation session renewed by $effectiveDurationMin minute(s)",
        )
    }

    fun stopSessionViaAdb(reason: String = DEFAULT_STOP_REASON): AdbSessionControlResult {
        val normalizedReason = reason.trim().ifEmpty { DEFAULT_STOP_REASON }
        sessionManager.revokeSession(normalizedReason)
        return AdbSessionControlResult.Success(
            status = sessionStatus(),
            message = "ADB automation session stopped",
        )
    }

    fun revokeAutoStartAuthorization(
        reason: String = REVOCATION_REASON_PREAUTH_REVOKED,
    ): AdbSessionStatusSnapshot {
        sessionManager.revokeSession(reason)
        preAuthStore.revokeAll()
        return sessionStatus()
    }

    fun isPluginAutoUpdatePreAuthorized(pluginId: String): Boolean {
        val normalizedId = pluginId.trim()
        if (normalizedId.isEmpty()) return false
        if (sessionManager.isPluginDevAutoUpdateAllowed(normalizedId)) return true
        if (!sessionManager.hasScope(AdbAutomationScope.PLUGIN_INSTALL)) return false
        val preAuth = preAuthStore.currentConfig()
        return preAuth.isEffective(wallClockMs()) && normalizedId in preAuth.allowedPluginIds
    }

    fun addPreAuthorizedPluginId(pluginId: String): AdbPreAuthConfig {
        val updated = preAuthStore.addAllowedPluginId(pluginId)
        if (sessionManager.hasScope(AdbAutomationScope.PLUGIN_INSTALL)) {
            sessionManager.setPluginDevAutoUpdateAllowed(pluginId.trim(), true)
        }
        return updated
    }

    fun removePreAuthorizedPluginId(pluginId: String): AdbPreAuthConfig {
        val normalized = pluginId.trim()
        val updated = preAuthStore.removeAllowedPluginId(normalized)
        if (normalized.isNotEmpty() && sessionManager.isSessionActive()) {
            sessionManager.setPluginDevAutoUpdateAllowed(normalized, false)
        }
        return updated
    }

    fun addPreAuthorizedPluginTestId(pluginId: String): AdbPreAuthConfig {
        val updated = preAuthStore.addAllowedPluginTestId(pluginId)
        synchronized(pluginTestLock) {
            val session = sessionManager.currentSnapshot()
            if (session.isActive && session.sessionId == preAuthSessionId &&
                AdbAutomationScope.PLUGIN_TEST_READ in session.grantedScopes
            ) {
                preAuthPluginTestAllowlist = updated.allowedPluginTestIds.toSet()
            }
        }
        return updated
    }

    fun removePreAuthorizedPluginTestId(pluginId: String): AdbPreAuthConfig {
        val normalized = pluginId.trim()
        val updated = preAuthStore.removeAllowedPluginTestId(normalized)
        synchronized(pluginTestLock) {
            if (normalized.isNotEmpty()) {
                preAuthPluginTestAllowlist = preAuthPluginTestAllowlist - normalized
            }
        }
        return updated
    }

    /**
     * Returns the pre-authorized `pluginId` ceiling when the active session was started via ADB
     * pre-authorization, or `null` when the session was explicitly started by a human in Settings.
     */
    fun activePreAuthPluginTestCeiling(): Set<String>? {
        val session = sessionManager.currentSnapshot()
        if (!session.isActive) return emptySet()
        val (matchedPreAuthSession, snapshotAllowlist) = synchronized(pluginTestLock) {
            (session.sessionId != null && session.sessionId == preAuthSessionId) to preAuthPluginTestAllowlist
        }
        if (!matchedPreAuthSession) return null
        val preAuth = preAuthStore.currentConfig()
        if (!preAuth.isEffective(wallClockMs())) return emptySet()
        return snapshotAllowlist.intersect(preAuth.allowedPluginTestIds)
    }

    /**
     * Checks whether read/contract testing is authorized for [pluginId] in the active session,
     * enforcing per-`pluginId` bounds whenever the session originated from ADB pre-authorization.
     */
    fun isPluginTestReadAuthorized(pluginId: String): Boolean {
        val normalizedId = pluginId.trim()
        if (normalizedId.isEmpty()) return false
        val session = sessionManager.currentSnapshot()
        if (!session.isActive || AdbAutomationScope.PLUGIN_TEST_READ !in session.grantedScopes) {
            return false
        }
        val ceiling = activePreAuthPluginTestCeiling() ?: return true
        return normalizedId in ceiling
    }

    private fun validatePreAuthActive(preAuth: AdbPreAuthConfig): AdbSessionControlResult.Denied? {
        if (!preAuth.enabled) {
            return AdbSessionControlResult.Denied(
                errorCode = AutomationErrorCodes.PREAUTH_DISABLED,
                message = "ADB auto-start pre-authorization is disabled",
            )
        }
        if (preAuth.isExpired(wallClockMs())) {
            return AdbSessionControlResult.Denied(
                errorCode = AutomationErrorCodes.PREAUTH_EXPIRED,
                message = "ADB auto-start pre-authorization has expired",
            )
        }
        return null
    }

    private fun validateDeviceAndForeground(): AdbSessionControlResult.Denied? {
        val lifecycle = lifecycleGuard.state.value
        if (lifecycle.isKeyguardLocked || !lifecycle.isInteractive) {
            return AdbSessionControlResult.Denied(
                errorCode = AutomationErrorCodes.DEVICE_LOCKED,
                message = "Device must be unlocked and interactive to start or renew an ADB session",
            )
        }
        if (!lifecycle.isForeground) {
            return AdbSessionControlResult.Denied(
                errorCode = AutomationErrorCodes.APP_NOT_IN_FOREGROUND,
                message = "WeiloX must be in the foreground to start or renew an ADB session",
            )
        }
        return null
    }

    private fun clampRequestedDuration(requestedDurationMin: Int?, maxAllowedMinutes: Int): Int {
        val cap = maxAllowedMinutes.coerceAtLeast(1)
        val raw = requestedDurationMin ?: cap
        return raw.coerceIn(1, cap)
    }

    private fun syncPreAuthorizedGrantsIntoSession(
        preAuth: AdbPreAuthConfig,
        grantedScopes: Set<AdbAutomationScope>,
    ) {
        if (AdbAutomationScope.PLUGIN_INSTALL in grantedScopes) {
            for (pluginId in preAuth.allowedPluginIds) {
                sessionManager.setPluginDevAutoUpdateAllowed(pluginId, true)
            }
        }
        if (AdbAutomationScope.PLAYLIST_READ in grantedScopes) {
            for (entry in preAuth.allowedPlaylistReadAccounts) {
                val key = parsePlaylistReadAccountKey(entry) ?: continue
                sessionManager.grantPlaylistScope(
                    key = key,
                    permissions = PlaylistScopePermissions(canRead = true),
                )
            }
        }
    }

    companion object {
        const val DEFAULT_STOP_REASON: String = "stopped_by_adb"
        const val REVOCATION_REASON_PREAUTH_REVOKED: String = "preauth_revoked"
        private const val MILLIS_PER_MINUTE: Long = 60_000L

        fun createForTesting(
            preAuthStore: AdbPreAuthStore,
            sessionManager: AdbAutomationSessionManager,
            lifecycleGuard: AutomationLifecycleGuard,
            wallClockMs: () -> Long = { System.currentTimeMillis() },
        ): AdbPreAuthSessionController = AdbPreAuthSessionController(
            preAuthStore = preAuthStore,
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            wallClockMs = wallClockMs,
        )
    }
}
