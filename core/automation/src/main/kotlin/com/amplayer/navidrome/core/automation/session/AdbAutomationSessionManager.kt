package com.amplayer.navidrome.core.automation.session

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure in-memory state machine governing the active ADB automation session, independent
 * capability scopes, per-account playlist mutation grants, plugin dev auto-update allowlist,
 * and 256-bit loopback MCP bearer token authentication.
 *
 * Session state and bearer tokens live strictly in memory and are never persisted to disk;
 * process death or revocation clears all secrets immediately.
 */
@Singleton
class AdbAutomationSessionManager @Inject constructor(
    private val clock: MonotonicClock,
) {
    private val lock = Any()
    private val secureRandom = SecureRandom()
    private val revocationListeners = CopyOnWriteArrayList<SessionRevocationListener>()

    private var active: Boolean = false
    private var sessionId: String? = null
    private var grantedScopes: Set<AdbAutomationScope> = emptySet()
    private var startedAtElapsedMs: Long = 0L
    private var expiresAtElapsedMs: Long = 0L
    private val playlistGrants: LinkedHashMap<PlaylistScopeGrantKey, PlaylistScopePermissions> = LinkedHashMap()
    private val pluginDevAllowlist: LinkedHashSet<String> = LinkedHashSet()
    private var mcpBridgeEnabled: Boolean = false
    private var mcpTokenBytes: ByteArray? = null
    private var mcpTokenSha256: ByteArray? = null
    private var mcpTokenFingerprint: String? = null
    private var lastRevocationReason: String? = null
    private var generation: Long = 0L

    private val _sessionState = MutableStateFlow(AdbSessionSnapshot())
    val sessionState: StateFlow<AdbSessionSnapshot> = _sessionState.asStateFlow()

    fun startSession(
        scopes: Set<AdbAutomationScope>,
        ttlMs: Long = DEFAULT_TTL_MS,
        enableMcpBridge: Boolean = false,
    ): AdbSessionSnapshot {
        require(ttlMs in MIN_TTL_MS..MAX_TTL_MS) {
            "ttlMs must be between $MIN_TTL_MS and $MAX_TTL_MS ms, was $ttlMs"
        }
        var priorRevocation: SessionRevocationEvent? = null
        val snapshot = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            if (active) {
                priorRevocation = buildRevocationEventLocked(REVOCATION_REASON_REPLACED, now)
                clearSessionStateLocked(REVOCATION_REASON_REPLACED)
            }
            generation += 1L
            active = true
            sessionId = generateRandomHex(SESSION_ID_BYTES)
            val normalizedScopes = if (enableMcpBridge) {
                scopes + AdbAutomationScope.MCP_LOOPBACK
            } else {
                scopes - AdbAutomationScope.MCP_LOOPBACK
            }
            grantedScopes = normalizedScopes.toSet()
            startedAtElapsedMs = now
            expiresAtElapsedMs = now + ttlMs
            lastRevocationReason = null
            mcpBridgeEnabled = enableMcpBridge
            if (enableMcpBridge) {
                generateAndStoreMcpTokenLocked()
            } else {
                clearMcpTokenLocked()
            }
            publishSnapshotLocked(now)
        }
        priorRevocation?.let(::notifyRevocationListeners)
        return snapshot
    }

    fun setScopeEnabled(scope: AdbAutomationScope, enabled: Boolean): AdbSessionSnapshot {
        val (snapshot, expiredEvent) = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expired = expireIfNeededLocked(now)
            if (!active) {
                return@synchronized publishSnapshotLocked(now) to expired
            }
            grantedScopes = if (enabled) grantedScopes + scope else grantedScopes - scope
            if (scope == AdbAutomationScope.MCP_LOOPBACK) {
                mcpBridgeEnabled = enabled
                if (enabled) {
                    if (mcpTokenBytes == null) generateAndStoreMcpTokenLocked()
                } else {
                    clearMcpTokenLocked()
                }
            }
            if (hasNoPlaylistScopesLocked()) {
                playlistGrants.clear()
            }
            if (scope == AdbAutomationScope.PLUGIN_INSTALL && !enabled) {
                pluginDevAllowlist.clear()
            }
            publishSnapshotLocked(now) to expired
        }
        expiredEvent?.let(::notifyRevocationListeners)
        return snapshot
    }

    fun setScopes(scopes: Set<AdbAutomationScope>): AdbSessionSnapshot {
        val (snapshot, expiredEvent) = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expired = expireIfNeededLocked(now)
            if (!active) {
                return@synchronized publishSnapshotLocked(now) to expired
            }
            grantedScopes = scopes.toSet()
            val wantMcp = AdbAutomationScope.MCP_LOOPBACK in grantedScopes
            mcpBridgeEnabled = wantMcp
            if (wantMcp) {
                if (mcpTokenBytes == null) generateAndStoreMcpTokenLocked()
            } else {
                clearMcpTokenLocked()
            }
            if (hasNoPlaylistScopesLocked()) {
                playlistGrants.clear()
            }
            if (AdbAutomationScope.PLUGIN_INSTALL !in grantedScopes) {
                pluginDevAllowlist.clear()
            }
            publishSnapshotLocked(now) to expired
        }
        expiredEvent?.let(::notifyRevocationListeners)
        return snapshot
    }

    fun extendSession(additionalTtlMs: Long): AdbSessionSnapshot {
        require(additionalTtlMs > 0L) { "additionalTtlMs must be positive" }
        val (snapshot, expiredEvent) = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expired = expireIfNeededLocked(now)
            if (!active) {
                return@synchronized publishSnapshotLocked(now) to expired
            }
            val base = maxOf(now, expiresAtElapsedMs)
            expiresAtElapsedMs = minOf(base + additionalTtlMs, now + MAX_TTL_MS)
            publishSnapshotLocked(now) to expired
        }
        expiredEvent?.let(::notifyRevocationListeners)
        return snapshot
    }

    fun revokeSession(reason: String = REVOCATION_REASON_USER): AdbSessionSnapshot {
        val normalizedReason = reason.trim().ifEmpty { REVOCATION_REASON_USER }
        var revocationEvent: SessionRevocationEvent? = null
        val snapshot = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            if (active) {
                revocationEvent = buildRevocationEventLocked(normalizedReason, now)
                clearSessionStateLocked(normalizedReason)
            }
            publishSnapshotLocked(now)
        }
        revocationEvent?.let(::notifyRevocationListeners)
        return snapshot
    }

    fun refreshExpiryIfNeeded(): AdbSessionSnapshot {
        val (snapshot, expiredEvent) = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expired = expireIfNeededLocked(now)
            publishSnapshotLocked(now) to expired
        }
        expiredEvent?.let(::notifyRevocationListeners)
        return snapshot
    }

    fun currentSnapshot(): AdbSessionSnapshot = refreshExpiryIfNeeded()

    fun isSessionActive(): Boolean = refreshExpiryIfNeeded().isActive

    fun hasScope(scope: AdbAutomationScope): Boolean {
        val snapshot = refreshExpiryIfNeeded()
        return snapshot.isActive && scope in snapshot.grantedScopes
    }

    fun isScopeGranted(scope: AdbAutomationScope): Boolean = hasScope(scope)

    fun hasAllScopes(scopes: Set<AdbAutomationScope>): Boolean {
        val snapshot = refreshExpiryIfNeeded()
        return snapshot.isActive && snapshot.grantedScopes.containsAll(scopes)
    }

    fun grantPlaylistScope(
        key: PlaylistScopeGrantKey,
        permissions: PlaylistScopePermissions,
    ): AdbSessionSnapshot {
        val (snapshot, expiredEvent) = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expired = expireIfNeededLocked(now)
            if (!active) {
                return@synchronized publishSnapshotLocked(now) to expired
            }
            if (permissions.hasAnyPermission) {
                playlistGrants[key] = permissions
            } else {
                playlistGrants.remove(key)
            }
            publishSnapshotLocked(now) to expired
        }
        expiredEvent?.let(::notifyRevocationListeners)
        return snapshot
    }

    fun revokePlaylistScope(key: PlaylistScopeGrantKey): AdbSessionSnapshot {
        val (snapshot, expiredEvent) = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expired = expireIfNeededLocked(now)
            if (active) {
                playlistGrants.remove(key)
            }
            publishSnapshotLocked(now) to expired
        }
        expiredEvent?.let(::notifyRevocationListeners)
        return snapshot
    }

    /**
     * Invalidates every playlist mutation grant under [serverId] whose account differs from
     * [newAccountRef] (or all grants for [serverId] when [newAccountRef] is null/blank).
     */
    fun onServerAccountChanged(serverId: String, newAccountRef: String?): Int {
        if (serverId.isBlank()) return 0
        val normalizedNewRef = newAccountRef?.trim()?.takeIf { it.isNotEmpty() }
        val (removedCount, expiredEvent) = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expired = expireIfNeededLocked(now)
            val keysToRemove = playlistGrants.keys.filter { key ->
                key.serverId == serverId && key.accountRef != normalizedNewRef
            }
            keysToRemove.forEach { playlistGrants.remove(it) }
            if (keysToRemove.isNotEmpty()) {
                publishSnapshotLocked(now)
            }
            keysToRemove.size to expired
        }
        expiredEvent?.let(::notifyRevocationListeners)
        return removedCount
    }

    fun isPlaylistOperationAllowed(
        serverId: String,
        accountRef: String,
        operation: PlaylistScopeOperation,
        playlistId: String? = null,
    ): Boolean {
        val (allowed, expiredEvent) = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expired = expireIfNeededLocked(now)
            if (!active || operation.requiredScope !in grantedScopes) {
                return@synchronized false to expired
            }
            if (serverId.isBlank() || accountRef.isBlank()) {
                return@synchronized false to expired
            }
            val permissions = playlistGrants[PlaylistScopeGrantKey(serverId, accountRef)]
                ?: return@synchronized false to expired
            permissions.allows(operation, playlistId) to expired
        }
        expiredEvent?.let(::notifyRevocationListeners)
        return allowed
    }

    fun setPluginDevAutoUpdateAllowed(pluginId: String, allowed: Boolean): AdbSessionSnapshot {
        val normalizedId = pluginId.trim()
        require(normalizedId.isNotEmpty()) { "pluginId must not be blank" }
        val (snapshot, expiredEvent) = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expired = expireIfNeededLocked(now)
            if (!active) {
                return@synchronized publishSnapshotLocked(now) to expired
            }
            if (allowed) {
                pluginDevAllowlist.add(normalizedId)
            } else {
                pluginDevAllowlist.remove(normalizedId)
            }
            publishSnapshotLocked(now) to expired
        }
        expiredEvent?.let(::notifyRevocationListeners)
        return snapshot
    }

    fun isPluginDevAutoUpdateAllowed(pluginId: String): Boolean {
        val normalizedId = pluginId.trim()
        if (normalizedId.isEmpty()) return false
        val (allowed, expiredEvent) = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expired = expireIfNeededLocked(now)
            val permitted = active &&
                AdbAutomationScope.PLUGIN_INSTALL in grantedScopes &&
                normalizedId in pluginDevAllowlist
            permitted to expired
        }
        expiredEvent?.let(::notifyRevocationListeners)
        return allowed
    }

    fun setMcpBridgeEnabled(enabled: Boolean): AdbSessionSnapshot =
        setScopeEnabled(AdbAutomationScope.MCP_LOOPBACK, enabled)

    /**
     * Rotates the in-memory 256-bit MCP bearer token and returns the new token for local
     * human-initiated Settings UI display only. Never expose this value over automation IPC.
     */
    fun rotateMcpBearerToken(): String? {
        val (token, expiredEvent) = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expired = expireIfNeededLocked(now)
            if (!active || !mcpBridgeEnabled) {
                return@synchronized null to expired
            }
            val rotated = generateAndStoreMcpTokenLocked()
            publishSnapshotLocked(now)
            rotated to expired
        }
        expiredEvent?.let(::notifyRevocationListeners)
        return token
    }

    /**
     * Returns the current in-memory MCP bearer token for local Settings UI copy/reveal only.
     * Automation IPC layers must never invoke this method.
     */
    fun readMcpBearerTokenForLocalUi(): String? {
        val (token, expiredEvent) = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expired = expireIfNeededLocked(now)
            val value = if (active && mcpBridgeEnabled) {
                mcpTokenBytes?.let { String(it, Charsets.UTF_8) }
            } else {
                null
            }
            value to expired
        }
        expiredEvent?.let(::notifyRevocationListeners)
        return token
    }

    /**
     * Constant-time verification of a caller-supplied MCP bearer token against the active
     * 256-bit in-memory token using SHA-256 + [MessageDigest.isEqual].
     */
    fun verifyMcpBearerToken(candidate: String?): Boolean {
        val (matched, expiredEvent) = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expired = expireIfNeededLocked(now)
            val expectedDigest = mcpTokenSha256
            if (!active || !mcpBridgeEnabled || expectedDigest == null || candidate.isNullOrEmpty()) {
                return@synchronized false to expired
            }
            val candidateDigest = sha256(candidate.toByteArray(Charsets.UTF_8))
            MessageDigest.isEqual(expectedDigest, candidateDigest) to expired
        }
        expiredEvent?.let(::notifyRevocationListeners)
        return matched
    }

    fun addRevocationListener(listener: SessionRevocationListener): () -> Unit {
        revocationListeners.addIfAbsent(listener)
        return { revocationListeners.remove(listener) }
    }

    fun removeRevocationListener(listener: SessionRevocationListener) {
        revocationListeners.remove(listener)
    }

    private fun hasNoPlaylistScopesLocked(): Boolean =
        AdbAutomationScope.PLAYLIST_READ !in grantedScopes &&
            AdbAutomationScope.PLAYLIST_WRITE !in grantedScopes &&
            AdbAutomationScope.PLAYLIST_NAV !in grantedScopes

    private fun expireIfNeededLocked(now: Long): SessionRevocationEvent? {
        if (!active || now < expiresAtElapsedMs) return null
        val event = buildRevocationEventLocked(REVOCATION_REASON_EXPIRED, now)
        clearSessionStateLocked(REVOCATION_REASON_EXPIRED)
        publishSnapshotLocked(now)
        return event
    }

    private fun buildRevocationEventLocked(reason: String, now: Long): SessionRevocationEvent =
        SessionRevocationEvent(
            sessionId = sessionId,
            reason = reason,
            category = AutomationInterruptCategory.SESSION_REVOKED,
            revokedAtElapsedMs = now,
            generation = generation,
        )

    private fun clearSessionStateLocked(reason: String) {
        active = false
        sessionId = null
        grantedScopes = emptySet()
        startedAtElapsedMs = 0L
        expiresAtElapsedMs = 0L
        playlistGrants.clear()
        pluginDevAllowlist.clear()
        mcpBridgeEnabled = false
        clearMcpTokenLocked()
        lastRevocationReason = reason
    }

    private fun generateAndStoreMcpTokenLocked(): String {
        clearMcpTokenLocked()
        val tokenString = generateRandomHex(MCP_TOKEN_ENTROPY_BYTES)
        val rawUtf8 = tokenString.toByteArray(Charsets.UTF_8)
        val digest = sha256(rawUtf8)
        mcpTokenBytes = rawUtf8
        mcpTokenSha256 = digest
        mcpTokenFingerprint = digest.toHexPrefix(FINGERPRINT_BYTES)
        return tokenString
    }

    private fun clearMcpTokenLocked() {
        mcpTokenBytes?.fill(0)
        mcpTokenBytes = null
        mcpTokenSha256?.fill(0)
        mcpTokenSha256 = null
        mcpTokenFingerprint = null
    }

    private fun publishSnapshotLocked(now: Long): AdbSessionSnapshot {
        val remaining = if (active) (expiresAtElapsedMs - now).coerceAtLeast(0L) else 0L
        val snapshot = AdbSessionSnapshot(
            isActive = active,
            sessionId = sessionId,
            grantedScopes = grantedScopes,
            startedAtElapsedMs = startedAtElapsedMs,
            expiresAtElapsedMs = expiresAtElapsedMs,
            remainingDurationMs = remaining,
            playlistGrants = playlistGrants.toMap(),
            pluginDevAutoUpdateAllowlist = pluginDevAllowlist.toSet(),
            mcpBridgeEnabled = mcpBridgeEnabled,
            hasMcpBearerToken = mcpTokenBytes != null,
            mcpTokenFingerprint = mcpTokenFingerprint,
            lastRevocationReason = lastRevocationReason,
            generation = generation,
        )
        _sessionState.value = snapshot
        return snapshot
    }

    private fun notifyRevocationListeners(event: SessionRevocationEvent) {
        for (listener in revocationListeners) {
            listener.onSessionRevoked(event)
        }
    }

    private fun generateRandomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        secureRandom.nextBytes(bytes)
        return bytes.toHexPrefix(byteCount)
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun ByteArray.toHexPrefix(count: Int): String {
        val limit = count.coerceAtMost(size)
        val chars = CharArray(limit * 2)
        for (i in 0 until limit) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = HEX_DIGITS[v ushr 4]
            chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(chars)
    }

    companion object {
        const val MIN_TTL_MS: Long = 60_000L
        const val DEFAULT_TTL_MS: Long = 15L * 60_000L
        const val MAX_TTL_MS: Long = 120L * 60_000L

        const val REVOCATION_REASON_USER: String = "user_revoked"
        const val REVOCATION_REASON_EXPIRED: String = "session_expired"
        const val REVOCATION_REASON_REPLACED: String = "session_replaced"

        const val MCP_TOKEN_ENTROPY_BYTES: Int = 32
        private const val SESSION_ID_BYTES: Int = 16
        private const val FINGERPRINT_BYTES: Int = 4
        private val HEX_DIGITS: CharArray = "0123456789abcdef".toCharArray()
    }
}
