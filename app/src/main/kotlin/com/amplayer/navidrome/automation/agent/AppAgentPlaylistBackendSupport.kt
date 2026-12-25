package com.amplayer.navidrome.automation.agent

import com.amplayer.navidrome.core.automation.agent.AgentBackendFailureKind
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistMutationStatus
import com.amplayer.navidrome.core.automation.agent.AgentResolvedTrack
import com.amplayer.navidrome.core.automation.agent.AgentTaskBudget
import com.amplayer.navidrome.core.automation.agent.AgentToolErrorCodes
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginSourceException
import java.io.IOException
import java.net.SocketTimeoutException

private const val BUDGET_EXCEEDED_EXCEPTION_NAME: String = "PluginTrafficBudgetExceededException"

/**
 * Canonical per-account identifier for a signed-in plugin source, shared between
 * [AppAgentPlaylistBackend] and Settings per-account playlist grant controls.
 */
internal fun resolvePluginAccountRef(plugin: InstalledPlugin): String? {
    if (!plugin.authState.loggedIn) return null
    val raw = plugin.authState.account?.id?.trim()?.takeIf { it.isNotEmpty() }
        ?: plugin.authState.account?.nickname?.trim()?.takeIf { it.isNotEmpty() }
        ?: "account:${plugin.pluginId}"
    return raw.replace('|', '_')
}

internal data class AgentMappedFailure(
    val kind: AgentBackendFailureKind,
    val retryAfterMs: Long? = null,
    val unknownRecovery: Boolean = false,
    val errorCode: String? = null,
    val message: String? = null,
)

internal fun mapAgentPluginFailure(
    err: Throwable,
    serverId: ServerId,
    budget: AgentTaskBudget,
    rateLimitInspector: PluginRateLimitInspector,
    isWrite: Boolean,
): AgentMappedFailure {
    val pluginErr = findCause<PluginSourceException>(err)
    if (pluginErr != null) {
        val isBudgetExhausted = pluginErr.code == PluginErrorCode.RATE_LIMITED &&
            pluginErr.retryAfterMs == null &&
            (budget.isExhausted() || pluginErr.javaClass.simpleName == BUDGET_EXCEEDED_EXCEPTION_NAME)
        if (isBudgetExhausted) {
            return AgentMappedFailure(
                kind = AgentBackendFailureKind.BUDGET_EXCEEDED,
                errorCode = AgentToolErrorCodes.BUDGET_EXCEEDED,
                message = pluginErr.message ?: "HTTP request budget exhausted",
            )
        }
        return when (pluginErr.code) {
            PluginErrorCode.RATE_LIMITED -> {
                val snapshot = serverId.pluginScopeKeyOrNull?.let(rateLimitInspector::rateLimitSnapshot)
                val retryAfter = pluginErr.retryAfterMs
                    ?: snapshot?.takeIf { it.isCoolingDown && !it.unknownRecovery }?.remainingCooldownMs
                val unknownRecovery = pluginErr.unknownRecovery ||
                    (retryAfter == null && snapshot?.unknownRecovery == true)
                AgentMappedFailure(
                    kind = AgentBackendFailureKind.RATE_LIMITED,
                    retryAfterMs = retryAfter,
                    unknownRecovery = unknownRecovery,
                    errorCode = AgentToolErrorCodes.RATE_LIMITED,
                    message = pluginErr.message,
                )
            }
            PluginErrorCode.VERIFICATION_REQUIRED,
            PluginErrorCode.STREAM_PROTECTION_REQUIRED,
            -> AgentMappedFailure(
                kind = AgentBackendFailureKind.REQUIRES_VERIFICATION,
                retryAfterMs = pluginErr.retryAfterMs,
                unknownRecovery = pluginErr.unknownRecovery,
                errorCode = AgentToolErrorCodes.REQUIRES_VERIFICATION,
                message = pluginErr.message,
            )
            PluginErrorCode.AUTH_REQUIRED,
            PluginErrorCode.AUTH_EXPIRED,
            -> AgentMappedFailure(
                kind = AgentBackendFailureKind.REQUIRES_LOGIN,
                errorCode = AgentToolErrorCodes.REQUIRES_LOGIN,
                message = pluginErr.message,
            )
            PluginErrorCode.UNSUPPORTED -> AgentMappedFailure(
                kind = AgentBackendFailureKind.CAPABILITY_UNSUPPORTED,
                errorCode = AgentToolErrorCodes.CAPABILITY_UNSUPPORTED,
                message = pluginErr.message,
            )
            PluginErrorCode.TIMEOUT -> AgentMappedFailure(
                kind = if (isWrite) AgentBackendFailureKind.UNVERIFIED else AgentBackendFailureKind.FAILED,
                errorCode = if (isWrite) AgentToolErrorCodes.UNVERIFIED_MUTATION else null,
                message = pluginErr.message,
            )
            else -> AgentMappedFailure(
                kind = AgentBackendFailureKind.FAILED,
                retryAfterMs = pluginErr.retryAfterMs,
                unknownRecovery = pluginErr.unknownRecovery,
                message = pluginErr.message,
            )
        }
    }
    if (err is UnsupportedOperationException) {
        return AgentMappedFailure(
            kind = AgentBackendFailureKind.CAPABILITY_UNSUPPORTED,
            errorCode = AgentToolErrorCodes.CAPABILITY_UNSUPPORTED,
            message = err.message,
        )
    }
    if (isWrite && (findCause<SocketTimeoutException>(err) != null || findCause<IOException>(err) != null)) {
        return AgentMappedFailure(
            kind = AgentBackendFailureKind.UNVERIFIED,
            errorCode = AgentToolErrorCodes.UNVERIFIED_MUTATION,
            message = err.message,
        )
    }
    return AgentMappedFailure(kind = AgentBackendFailureKind.FAILED, message = err.message)
}

internal fun AgentBackendFailureKind.toAgentMutationStatus(): AgentPlaylistMutationStatus = when (this) {
    AgentBackendFailureKind.RATE_LIMITED -> AgentPlaylistMutationStatus.RATE_LIMITED
    AgentBackendFailureKind.REQUIRES_VERIFICATION -> AgentPlaylistMutationStatus.REQUIRES_VERIFICATION
    AgentBackendFailureKind.ACCOUNT_CHANGED -> AgentPlaylistMutationStatus.ACCOUNT_CHANGED
    AgentBackendFailureKind.UNVERIFIED -> AgentPlaylistMutationStatus.UNVERIFIED
    else -> AgentPlaylistMutationStatus.FAILED
}

internal fun Song.toAgentResolvedTrack(serverId: String, accountRef: String): AgentResolvedTrack =
    AgentResolvedTrack(
        songId = id,
        serverId = serverId,
        accountRef = accountRef,
        title = title,
        artist = displayArtist,
        album = albumTitle.orEmpty(),
        durationSec = durationSec,
        opaquePayloadJson = sourcePayloadJson,
    )

internal fun AgentResolvedTrack.toDomainSong(serverId: ServerId): Song = Song(
    id = songId,
    serverId = serverId,
    title = title.ifBlank { songId },
    displayArtist = artist,
    albumTitle = album.takeIf { it.isNotBlank() },
    durationMs = durationSec.coerceAtLeast(0) * 1_000L,
    sourcePayloadJson = opaquePayloadJson,
)

private inline fun <reified T : Throwable> findCause(err: Throwable): T? {
    var cur: Throwable? = err
    var depth = 0
    while (cur != null && depth < 8) {
        if (cur is T) return cur
        cur = cur.cause
        depth++
    }
    return null
}
