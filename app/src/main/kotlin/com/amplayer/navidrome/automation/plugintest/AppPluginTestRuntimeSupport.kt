package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.core.automation.plugintest.PluginTestCachedEntity
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionOutcome
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionRequest
import com.amplayer.navidrome.core.automation.plugintest.PluginTestLyricProbe
import com.amplayer.navidrome.core.automation.plugintest.PluginTestProducedEntity
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginDiagnosticRedactor
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginTrafficBudgetTracker
import com.amplayer.navidrome.core.source.PluginTrafficContext
import com.amplayer.navidrome.core.source.PluginTrafficPriority
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestHookCatalog
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSanitizer
import java.util.Locale

/**
 * Shared entity reconstruction, opaque output mapping, LOW-priority traffic context creation,
 * stream/lyric summarization, and failure classification helpers for [AppPluginTestRuntimeSpi].
 */
internal object AppPluginTestRuntimeSupport {

    fun parseServerId(rawServerId: String): ServerId = ServerId(rawServerId.trim())

    fun buildLowPriorityTrafficContext(
        request: PluginTestHookExecutionRequest,
        budgetTracker: PluginTrafficBudgetTracker,
    ): PluginTrafficContext = PluginTrafficContext(
        priority = PluginTrafficPriority.LOW,
        accountScopeKey = request.accountRef?.takeIf { it.isNotBlank() } ?: "anon",
        endpointTag = "ptf:${request.hookName}",
        isAgentRequest = true,
        budget = budgetTracker,
    )

    fun reconstructSong(
        serverId: ServerId,
        cached: PluginTestCachedEntity?,
        params: Map<String, String>,
    ): Song? {
        val id = cached?.entityId?.takeIf { it.isNotBlank() }
            ?: params["songId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: params["id"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val title = cached?.title?.takeIf { it.isNotBlank() }
            ?: params["title"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: id
        val artist = cached?.subtitle?.takeIf { it.isNotBlank() }
            ?: params["artist"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Unknown Artist"
        return Song(
            id = id,
            serverId = serverId,
            title = title,
            displayArtist = artist,
            sourcePayloadJson = cached?.sourcePayloadJson,
        )
    }

    fun reconstructAlbum(
        serverId: ServerId,
        cached: PluginTestCachedEntity?,
        params: Map<String, String>,
    ): Album? {
        val id = cached?.entityId?.takeIf { it.isNotBlank() }
            ?: params["albumId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: params["id"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val title = cached?.title?.takeIf { it.isNotBlank() }
            ?: params["title"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: id
        val artist = cached?.subtitle?.takeIf { it.isNotBlank() }
            ?: params["artist"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Unknown Artist"
        return Album(
            id = id,
            serverId = serverId,
            title = title,
            displayArtist = artist,
            sourcePayloadJson = cached?.sourcePayloadJson,
        )
    }

    fun reconstructArtist(
        serverId: ServerId,
        cached: PluginTestCachedEntity?,
        params: Map<String, String>,
    ): Artist? {
        val id = cached?.entityId?.takeIf { it.isNotBlank() }
            ?: params["artistId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: params["id"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val name = cached?.title?.takeIf { it.isNotBlank() }
            ?: params["name"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: id
        return Artist(
            id = id,
            serverId = serverId,
            name = name,
            sourcePayloadJson = cached?.sourcePayloadJson,
        )
    }

    fun reconstructPlaylist(
        serverId: ServerId,
        cached: PluginTestCachedEntity?,
        params: Map<String, String>,
    ): Playlist? {
        val id = cached?.entityId?.takeIf { it.isNotBlank() }
            ?: params["playlistId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: params["sheetId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: params["id"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val name = cached?.title?.takeIf { it.isNotBlank() }
            ?: params["name"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: params["title"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: id
        return Playlist(
            id = id,
            serverId = serverId,
            name = name,
            sourcePayloadJson = cached?.sourcePayloadJson,
        )
    }

    fun reconstructPodcast(
        serverId: ServerId,
        cached: PluginTestCachedEntity?,
        params: Map<String, String>,
    ): Podcast? {
        val id = cached?.entityId?.takeIf { it.isNotBlank() }
            ?: params["podcastId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: params["id"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val title = cached?.title?.takeIf { it.isNotBlank() }
            ?: params["title"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: id
        val host = cached?.subtitle?.takeIf { it.isNotBlank() }
            ?: params["host"]?.trim().orEmpty()
        return Podcast(
            id = id,
            title = title,
            host = host,
            sourcePayloadJson = cached?.sourcePayloadJson,
            serverId = serverId,
        )
    }

    fun Song.toProducedEntity(): PluginTestProducedEntity = PluginTestProducedEntity(
        kind = PluginTestEntityKind.SONG,
        entityId = id,
        title = title,
        subtitle = displayArtist,
        sourcePayloadJson = sourcePayloadJson,
    )

    fun Album.toProducedEntity(): PluginTestProducedEntity = PluginTestProducedEntity(
        kind = PluginTestEntityKind.ALBUM,
        entityId = id,
        title = title,
        subtitle = displayArtist,
        sourcePayloadJson = sourcePayloadJson,
    )

    fun Artist.toProducedEntity(): PluginTestProducedEntity = PluginTestProducedEntity(
        kind = PluginTestEntityKind.ARTIST,
        entityId = id,
        title = name,
        sourcePayloadJson = sourcePayloadJson,
    )

    fun Playlist.toProducedEntity(): PluginTestProducedEntity = PluginTestProducedEntity(
        kind = PluginTestEntityKind.PLAYLIST,
        entityId = id,
        title = name,
        subtitle = owner,
        sourcePayloadJson = sourcePayloadJson,
    )

    fun Podcast.toProducedEntity(): PluginTestProducedEntity = PluginTestProducedEntity(
        kind = PluginTestEntityKind.PODCAST,
        entityId = id,
        title = title,
        subtitle = host.takeIf { it.isNotBlank() },
        sourcePayloadJson = sourcePayloadJson,
    )

    fun PluginLibrarySectionSpec.toProducedEntity(): PluginTestProducedEntity = PluginTestProducedEntity(
        kind = PluginTestEntityKind.LIBRARY_SECTION,
        entityId = id,
        title = title,
        subtitle = itemType.wireValue,
    )

    fun toLyricProbe(raw: PluginRawLyrics): PluginTestLyricProbe = PluginTestLyricProbe(
        hasStructuredLines = raw.lines.isNotEmpty(),
        hasRawYrc = !raw.rawYrc.isNullOrBlank(),
        hasRawLrc = !raw.rawLrc.isNullOrBlank(),
        hasTranslation = !raw.translation.isNullOrBlank() ||
            raw.lines.any { !it.translation.isNullOrBlank() },
        rawLyricText = raw.rawYrc?.takeIf { it.isNotBlank() }
            ?: raw.rawLrc?.takeIf { it.isNotBlank() }
            ?: raw.lines.joinToString("\n") { it.text }.takeIf { it.isNotBlank() },
        translationText = raw.translation?.takeIf { it.isNotBlank() },
        rawLyrics = raw,
    )

    fun parseQualityTier(raw: String?): AudioQualityTier {
        val cleaned = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when (cleaned) {
            "low", "128k" -> AudioQualityTier.LOW
            "standard", "192k" -> AudioQualityTier.STANDARD
            "high", "320k" -> AudioQualityTier.HIGH
            "lossless", "flac", "super" -> AudioQualityTier.LOSSLESS
            "hires", "hi_res", "flac24bit" -> AudioQualityTier.HI_RES
            else -> AudioQualityTier.HIGH
        }
    }

    fun sanitizeResolvedStreamOutcome(
        resolved: ResolvedStreamMedia?,
        budgetTracker: PluginTrafficBudgetTracker,
        durationMs: Long,
        bypassCache: Boolean,
    ): PluginTestHookExecutionOutcome {
        if (resolved == null) {
            return PluginTestHookExecutionOutcome(
                ok = false,
                expected = "non-null ResolvedStreamMedia",
                actual = "null stream media returned",
                durationMs = durationMs,
                httpRequestCount = budgetTracker.httpRequestsUsed(),
                failedStage = "resolve_stream",
                rootCauseCategory = PluginTestRootCauseCategory.HOOK_IMPLEMENTATION_ERROR,
            )
        }
        val safeUrl = PluginDiagnosticRedactor.redactUrl(resolved.uri)
        val checks = listOf(
            PluginTestContractCheck("stream_uri_non_blank", resolved.uri.isNotBlank(), "non-blank uri", "present"),
            PluginTestContractCheck("stream_format_valid", true, "supported format", resolved.effectiveStreamFormat.name),
            PluginTestContractCheck(
                "drm_sabr_mutually_exclusive",
                !(resolved.drm != null && resolved.sabr != null),
                "drm and sabr mutually exclusive",
                "drm=${resolved.drm != null}, sabr=${resolved.sabr != null}",
            ),
        )
        return PluginTestHookExecutionOutcome(
            ok = checks.all { it.passed },
            expected = "valid sanitized ResolvedStreamMedia",
            actual = "format=${resolved.effectiveStreamFormat.name}, quality=${resolved.actualQuality.name}, " +
                "preview=${resolved.isPreview}, drm=${resolved.drm?.scheme?.wireKey ?: "none"}, " +
                "sabr=${resolved.sabr != null}, headersCount=${resolved.headers.size}, url=$safeUrl",
            durationMs = durationMs,
            httpRequestCount = budgetTracker.httpRequestsUsed(),
            cacheHit = if (bypassCache) false else null,
            entityCount = 1,
            contractChecks = checks,
        )
    }

    fun mapFailureOutcome(
        pluginId: String,
        hookName: String,
        err: Throwable,
        budgetTracker: PluginTrafficBudgetTracker,
        rateLimitInspector: PluginRateLimitInspector,
        durationMs: Long,
    ): PluginTestHookExecutionOutcome {
        val pluginErr = findCause<PluginSourceException>(err)
        val rateSnap = rateLimitInspector.rateLimitSnapshot(pluginId)
        val code = pluginErr?.code?.name ?: if (err is UnsupportedOperationException) PluginErrorCode.UNSUPPORTED.name else null
        val httpStatus = pluginErr?.httpStatus
        val retryAfterMs = pluginErr?.retryAfterMs
            ?: if (pluginErr?.code == PluginErrorCode.RATE_LIMITED && rateSnap.isCoolingDown && !rateSnap.unknownRecovery) {
                rateSnap.remainingCooldownMs
            } else {
                null
            }
        val unknownRecovery = pluginErr?.unknownRecovery == true ||
            (pluginErr?.code == PluginErrorCode.RATE_LIMITED && retryAfterMs == null && rateSnap.unknownRecovery)
        val cooldownState = when {
            retryAfterMs != null -> "cooldown_${retryAfterMs}ms"
            unknownRecovery -> "cooldown_unknown_recovery"
            rateSnap.isCoolingDown -> "cooldown_${rateSnap.remainingCooldownMs}ms"
            else -> null
        }
        val rootCause = PluginTestHookCatalog.classifyRootCause(
            businessErrorCode = code,
            httpStatus = httpStatus,
            failedStage = "hook:$hookName",
        )
        val safeMsg = PluginTestSanitizer.sanitizeText(pluginErr?.message ?: err.message ?: err.javaClass.simpleName)
        return PluginTestHookExecutionOutcome(
            ok = false,
            actual = safeMsg,
            durationMs = durationMs,
            httpRequestCount = budgetTracker.httpRequestsUsed(),
            networkError = if (pluginErr?.code == PluginErrorCode.NETWORK || pluginErr?.code == PluginErrorCode.TIMEOUT) safeMsg else null,
            httpStatus = httpStatus,
            businessErrorCode = code,
            cooldownState = cooldownState,
            retryAfterMs = retryAfterMs,
            unknownRecovery = unknownRecovery,
            failedStage = "hook:$hookName",
            rootCauseCategory = rootCause,
        )
    }

    fun missingSeedOutcome(hookName: String, requiredParam: String): PluginTestHookExecutionOutcome =
        PluginTestHookExecutionOutcome(
            ok = false,
            actual = "Hook '$hookName' requires '$requiredParam' or a cached entityRef",
            failedStage = "seed_validation",
            rootCauseCategory = PluginTestRootCauseCategory.CONTRACT_MISMATCH,
        )

    private inline fun <reified T : Throwable> findCause(root: Throwable): T? {
        var cur: Throwable? = root
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is T) return cur
            cur = cur.cause
            depth++
        }
        return null
    }
}
