package com.amplayer.navidrome.automation.streaming

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single-use, short-lived, section-scoped confirmation grant issued strictly in memory for
 * controlled ADB streaming backup import.
 */
data class BackupImportConfirmationGrant(
    val confirmToken: String,
    val tokenFingerprint: String,
    val allowedSections: Set<String>,
    val sessionId: String,
    val sessionGeneration: Long,
    val expiresAtElapsedMs: Long,
) {
    override fun toString(): String =
        "BackupImportConfirmationGrant(fingerprint=$tokenFingerprint, allowedSections=$allowedSections, expiresAtElapsedMs=$expiresAtElapsedMs)"
}

/**
 * Pure in-memory high-risk authorization gate for ADB streaming backup import.
 *
 * Disabled by default. Requires an active session with explicit high-risk scopes (`ui_act` +
 * `plugin_install`), foreground/unlocked host readiness, and a locally issued single-use
 * confirmation token bound to the current `(sessionId, sessionGeneration)` and approved sections.
 */
@Singleton
class AdbBackupImportAuthorizationGate @Inject constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val lifecycleGuard: AutomationLifecycleGuard,
    private val clock: MonotonicClock,
) {
    private val lock = Any()
    private val secureRandom = SecureRandom()

    private var activeGrant: StoredImportGrant? = null

    init {
        sessionManager.addRevocationListener {
            revokeAuthorization()
        }
    }

    /**
     * Issues a single-use, section-scoped confirmation token for local human-initiated opt-in.
     * Automation IPC must never call this method directly.
     */
    fun authorizeStreamingImport(
        allowedSections: Set<String> = AdbBackupSectionParser.ACTIVE_EXPORTABLE_SECTIONS,
        ttlMs: Long = DEFAULT_GRANT_TTL_MS,
        requireForegroundUnlocked: Boolean = true,
    ): BackupImportConfirmationGrant {
        require(ttlMs in MIN_GRANT_TTL_MS..MAX_GRANT_TTL_MS) {
            "Import confirmation TTL must be in $MIN_GRANT_TTL_MS..$MAX_GRANT_TTL_MS ms"
        }
        val cleanSections = allowedSections
            .filter { it in AdbBackupSectionParser.ACTIVE_EXPORTABLE_SECTIONS }
            .toSet()
        require(cleanSections.isNotEmpty()) {
            "At least one active backup section must be authorized"
        }
        val session = sessionManager.currentSnapshot()
        requireHighRiskSession(session)
        if (requireForegroundUnlocked) {
            requireInteractiveForegroundUnlocked()
        }

        val sessionId = requireNotNull(session.sessionId) { "Active session missing sessionId" }
        val now = clock.elapsedRealtimeMillis()
        val rawToken = generateRandomHex(TOKEN_ENTROPY_BYTES)
        val digest = sha256(rawToken.toByteArray(Charsets.UTF_8))
        val fingerprint = digest.toHexPrefix(FINGERPRINT_BYTES)
        val expiresAt = now + ttlMs

        synchronized(lock) {
            clearActiveGrantLocked()
            activeGrant = StoredImportGrant(
                tokenSha256 = digest,
                tokenFingerprint = fingerprint,
                allowedSections = cleanSections,
                sessionId = sessionId,
                sessionGeneration = session.generation,
                expiresAtElapsedMs = expiresAt,
            )
        }
        return BackupImportConfirmationGrant(
            confirmToken = rawToken,
            tokenFingerprint = fingerprint,
            allowedSections = cleanSections,
            sessionId = sessionId,
            sessionGeneration = session.generation,
            expiresAtElapsedMs = expiresAt,
        )
    }

    fun hasActiveAuthorization(): Boolean = synchronized(lock) {
        val grant = activeGrant ?: return false
        val session = sessionManager.currentSnapshot()
        if (!session.isActive || session.sessionId != grant.sessionId || session.generation != grant.sessionGeneration) {
            clearActiveGrantLocked()
            return false
        }
        if (clock.elapsedRealtimeMillis() >= grant.expiresAtElapsedMs) {
            clearActiveGrantLocked()
            return false
        }
        true
    }

    fun revokeAuthorization() {
        synchronized(lock) {
            clearActiveGrantLocked()
        }
    }

    /**
     * Validates high-risk session scopes, foreground/unlocked device state, explicit destructive
     * intent (`confirm=OVERWRITE_DEVICE_DATA`), single-use `confirm_token`, and section subset,
     * consuming the grant atomically on success.
     */
    fun validateAndConsume(
        session: AdbSessionSnapshot,
        requestedSections: Set<String>,
        confirmIntent: String?,
        confirmToken: String?,
        requireForegroundUnlocked: Boolean = true,
    ) {
        requireHighRiskSession(session)
        if (requireForegroundUnlocked) {
            requireInteractiveForegroundUnlocked()
        }
        if (confirmIntent?.trim() != REQUIRED_CONFIRM_INTENT) {
            throw SecurityException(
                "$ERROR_IMPORT_CONFIRMATION_REQUIRED: Explicit parameter '$QUERY_CONFIRM=$REQUIRED_CONFIRM_INTENT' is required",
            )
        }
        val candidateToken = confirmToken?.trim().orEmpty()
        if (candidateToken.isEmpty()) {
            throw SecurityException(
                "$ERROR_IMPORT_CONFIRMATION_REQUIRED: Missing single-use '$QUERY_CONFIRM_TOKEN'",
            )
        }

        synchronized(lock) {
            val grant = activeGrant ?: throw SecurityException(
                "$ERROR_IMPORT_CONFIRMATION_REQUIRED: No active high-risk streaming import authorization",
            )
            val now = clock.elapsedRealtimeMillis()
            if (session.sessionId != grant.sessionId || session.generation != grant.sessionGeneration) {
                clearActiveGrantLocked()
                throw SecurityException(
                    "$ERROR_INVALID_CONFIRMATION_TOKEN: Import authorization does not match active session",
                )
            }
            if (now >= grant.expiresAtElapsedMs) {
                clearActiveGrantLocked()
                throw SecurityException(
                    "$ERROR_CONFIRMATION_EXPIRED: Streaming import confirmation grant has expired",
                )
            }
            val candidateDigest = sha256(candidateToken.toByteArray(Charsets.UTF_8))
            if (!MessageDigest.isEqual(grant.tokenSha256, candidateDigest)) {
                throw SecurityException(
                    "$ERROR_INVALID_CONFIRMATION_TOKEN: Invalid streaming import confirmation token",
                )
            }
            val unauthorizedSections = requestedSections - grant.allowedSections
            if (unauthorizedSections.isNotEmpty()) {
                throw SecurityException(
                    "$ERROR_SECTION_NOT_AUTHORIZED: Section(s) not authorized for import: ${unauthorizedSections.sorted().joinToString(",")}",
                )
            }
            // Single-use token is consumed immediately so replays are impossible.
            clearActiveGrantLocked()
        }
    }

    private fun requireHighRiskSession(session: AdbSessionSnapshot) {
        if (!session.isActive) {
            throw SecurityException(
                "${AutomationErrorCodes.SESSION_INACTIVE}: ADB automation session is inactive or expired",
            )
        }
        val missing = REQUIRED_IMPORT_SCOPES - session.grantedScopes
        if (missing.isNotEmpty()) {
            throw SecurityException(
                "${AutomationErrorCodes.SCOPE_DENIED}: Controlled backup import requires explicit high-risk scopes: ${missing.joinToString(",") { it.wireName }}",
            )
        }
    }

    private fun requireInteractiveForegroundUnlocked() {
        val state = lifecycleGuard.state.value
        if (!state.isForeground || state.isKeyguardLocked || !state.isInteractive) {
            throw SecurityException(
                "$ERROR_DEVICE_NOT_READY: Controlled backup import requires unlocked interactive foreground app",
            )
        }
    }

    private fun clearActiveGrantLocked() {
        activeGrant?.tokenSha256?.fill(0)
        activeGrant = null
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

    private data class StoredImportGrant(
        val tokenSha256: ByteArray,
        val tokenFingerprint: String,
        val allowedSections: Set<String>,
        val sessionId: String,
        val sessionGeneration: Long,
        val expiresAtElapsedMs: Long,
    )

    companion object {
        const val QUERY_CONFIRM: String = "confirm"
        const val QUERY_CONFIRM_TOKEN: String = "confirm_token"
        const val REQUIRED_CONFIRM_INTENT: String = "OVERWRITE_DEVICE_DATA"

        const val ERROR_IMPORT_CONFIRMATION_REQUIRED: String = "import_confirmation_required"
        const val ERROR_INVALID_CONFIRMATION_TOKEN: String = "invalid_confirmation_token"
        const val ERROR_CONFIRMATION_EXPIRED: String = "confirmation_expired"
        const val ERROR_SECTION_NOT_AUTHORIZED: String = "section_not_authorized"
        const val ERROR_DEVICE_NOT_READY: String = "device_not_ready"

        val REQUIRED_IMPORT_SCOPES: Set<AdbAutomationScope> = setOf(
            AdbAutomationScope.UI_ACT,
            AdbAutomationScope.PLUGIN_INSTALL,
        )

        const val MIN_GRANT_TTL_MS: Long = 10_000L
        const val DEFAULT_GRANT_TTL_MS: Long = 5L * 60_000L
        const val MAX_GRANT_TTL_MS: Long = 15L * 60_000L
        private const val TOKEN_ENTROPY_BYTES: Int = 32
        private const val FINGERPRINT_BYTES: Int = 4
        private val HEX_DIGITS: CharArray = "0123456789abcdef".toCharArray()
    }
}
