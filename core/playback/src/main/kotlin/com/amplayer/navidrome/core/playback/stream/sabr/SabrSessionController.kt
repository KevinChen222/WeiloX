package com.amplayer.navidrome.core.playback.stream.sabr

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.subsonic.PluginOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.httpRetryAfterMillis
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal enum class SabrFetchStepOutcome {
    DELIVERED_MEDIA,
    END_OF_STREAM,
    CANCELED,
}

internal interface SabrSegmentSink {
    fun onFormatMetadata(durationMs: Long, endSegmentNum: Long, mimeType: String?)
    fun onInitSegment(rawBytes: ByteArray, compressionType: Int)
    fun onMediaSegment(header: SabrMediaHeader, rawBytes: ByteArray, compressionType: Int)
}

internal fun interface SabrSessionReloader {
    suspend fun reload(
        positionMs: Long,
        reloadContextBase64: String?,
        reloadToken: String?,
        correlationId: String,
    ): ResolvedStreamMedia?
}

/**
 * Per-playback-instance SABR v1 VoD audio transport and retry orchestrator.
 *
 * Delegates security & config validation to [SabrOutboundSecurity], mutable protocol state to
 * [SabrSessionState], and streaming UMP decoding to [SabrUmpResponseHandler]. Owns generation
 * fencing, active OkHttp `Call` cancellation, cancellable backoff waits, bounded retries, and
 * single coalesced session reload execution.
 */
internal class SabrSessionController(
    private val serverId: ServerId,
    private val songId: String,
    initialResolved: ResolvedStreamMedia,
    val selectedTrack: SabrSelectedAudioTrack,
    basePluginOkHttpClient: OkHttpClient,
    outboundUrlGuard: PluginOutboundUrlGuard = PluginOutboundUrlGuard.DEFAULT,
    private val reloader: SabrSessionReloader? = null,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    val correlationId: String = newCorrelationId(),
    private val elapsedMsProvider: () -> Long = { System.nanoTime() / 1_000_000L },
    private val nowEpochMsProvider: () -> Long = System::currentTimeMillis,
    private val maxTransientRetries: Int = DEFAULT_MAX_TRANSIENT_RETRIES,
    maxRedirects: Int = DEFAULT_MAX_REDIRECTS,
    maxReloadsPerSession: Int = DEFAULT_MAX_RELOADS_PER_SESSION,
    private val maxNoProgressResponses: Int = DEFAULT_MAX_NO_PROGRESS_RESPONSES,
    private val maxControlFollowupsPerStep: Int = DEFAULT_MAX_CONTROL_FOLLOWUPS_PER_STEP,
    private val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
    allowLoopbackHttpForTests: Boolean = false,
) {
    private enum class PostRoundOutcome {
        DELIVERED_MEDIA,
        END_OF_STREAM,
        CONTROL_CONTINUE,
        NO_PROGRESS,
        CANCELED,
    }

    private val sabrClient: OkHttpClient = PluginOkHttpClientFactory.createSabrClient(
        baseClient = basePluginOkHttpClient,
        followRedirects = false,
        retryOnConnectionFailure = false,
    )
    private val security = SabrOutboundSecurity(
        serverId = serverId,
        correlationId = correlationId,
        outboundUrlGuard = outboundUrlGuard,
        allowLoopbackHttpForTests = allowLoopbackHttpForTests,
    )
    private val state: SabrSessionState
    private val umpHandler: SabrUmpResponseHandler

    private val generation = AtomicLong(0L)
    private val released = AtomicBoolean(false)
    private val activeCall = AtomicReference<Call?>(null)
    private val sleepLock = ReentrantLock()
    private val sleepCondition = sleepLock.newCondition()
    private val reloadLock = Any()

    init {
        val validated = security.validateLaunchConfig(initialResolved, stagePrefix = "init")
        state = SabrSessionState(
            serverId = serverId,
            correlationId = correlationId,
            selectedTrack = selectedTrack,
            initialConfig = validated,
            elapsedMsProvider = elapsedMsProvider,
            maxRedirects = maxRedirects,
            maxReloadsPerSession = maxReloadsPerSession,
            maxBackoffMs = maxBackoffMs,
        )
        umpHandler = SabrUmpResponseHandler(
            correlationId = correlationId,
            state = state,
            elapsedMsProvider = elapsedMsProvider,
            logEvent = ::logEvent,
        )
        logEvent(
            level = PluginLogLevel.INFO,
            event = "sabr_session_start",
            message = "Starting SABR session cid=$correlationId song=$songId",
            detail = "itag=${selectedTrack.format.itag} container=${selectedTrack.container.canonicalMime} " +
                "bitrateBps=${selectedTrack.effectiveBitrateBps} candidates=${validated.audioFormats.size}",
        )
    }

    val currentGeneration: Long
        get() = generation.get()

    val isProtocolEofReached: Boolean
        get() = state.isProtocolEofReached

    val knownDurationMs: Long
        get() = state.knownDurationMs

    val bufferedEndPositionMs: Long
        get() = state.bufferedEndPositionMs

    fun onOutOfRangeSeek(targetPositionMs: Long): Long {
        val safeTargetMs = targetPositionMs.coerceAtLeast(0L)
        val newGen = generation.incrementAndGet()
        cancelCurrentCall()
        state.resetForOutOfRangeSeek(safeTargetMs)
        logEvent(
            level = PluginLogLevel.DEBUG,
            event = "sabr_seek",
            message = "Out-of-range SABR seek cid=$correlationId targetMs=$safeTargetMs gen=$newGen",
        )
        return newGen
    }

    fun cancelCurrentCall() {
        activeCall.getAndSet(null)?.cancel()
        sleepLock.withLock {
            sleepCondition.signalAll()
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        generation.incrementAndGet()
        cancelCurrentCall()
        val statsDetail = state.clearAndSummarizeStats()
        logEvent(
            level = PluginLogLevel.INFO,
            event = "sabr_session_end",
            message = "Released SABR session cid=$correlationId song=$songId",
            detail = statsDetail,
        )
    }

    /**
     * Executes one Media3 `Loader` pull cycle, issuing a SABR POST (and bounded control-only
     * followups such as `SABR_REDIRECT` / `SABR_CONTEXT_UPDATE` / `RELOAD_PLAYER_RESPONSE` /
     * transient retries) until either at least one new segment is delivered to [sink],
     * protocol EOF is confirmed, cancellation/generation change occurs, or a fatal error is thrown.
     */
    @Throws(IOException::class)
    fun fetchNextBatch(
        expectedGeneration: Long,
        playbackPositionMs: Long,
        playbackSpeed: Float,
        sink: SabrSegmentSink,
        isCanceled: () -> Boolean,
    ): SabrFetchStepOutcome {
        var controlFollowups = 0

        while (true) {
            if (isAborted(expectedGeneration, isCanceled)) return SabrFetchStepOutcome.CANCELED
            if (state.isProtocolEofReached) return SabrFetchStepOutcome.END_OF_STREAM
            if (controlFollowups > maxControlFollowupsPerStep) {
                return handleNoProgressOrThrow(
                    stage = "control_followup_cap",
                    detail = "Exceeded $maxControlFollowupsPerStep control-only followups without media",
                )
            }

            waitForScheduledBackoff(expectedGeneration, isCanceled)
            if (isAborted(expectedGeneration, isCanceled)) return SabrFetchStepOutcome.CANCELED

            if (state.isProactivelyExpired(nowEpochMsProvider())) {
                performCoalescedReload(
                    expectedGeneration = expectedGeneration,
                    positionMs = state.effectivePositionForReload(playbackPositionMs),
                    reloadContextBase64 = null,
                    reloadToken = null,
                    reason = "url_expired_precheck",
                    isCanceled = isCanceled,
                )
                controlFollowups++
                continue
            }

            val roundResult = executeSinglePostWithRetries(
                expectedGeneration = expectedGeneration,
                playbackPositionMs = playbackPositionMs,
                playbackSpeed = playbackSpeed,
                sink = sink,
                isCanceled = isCanceled,
            )
            if (isAborted(expectedGeneration, isCanceled)) return SabrFetchStepOutcome.CANCELED

            when (roundResult) {
                PostRoundOutcome.DELIVERED_MEDIA -> {
                    state.resetNoProgressCount()
                    return if (state.isProtocolEofReached) {
                        SabrFetchStepOutcome.END_OF_STREAM
                    } else {
                        SabrFetchStepOutcome.DELIVERED_MEDIA
                    }
                }
                PostRoundOutcome.END_OF_STREAM -> {
                    state.markProtocolEof()
                    return SabrFetchStepOutcome.END_OF_STREAM
                }
                PostRoundOutcome.CONTROL_CONTINUE -> {
                    controlFollowups++
                    continue
                }
                PostRoundOutcome.NO_PROGRESS -> {
                    val count = state.incrementNoProgressCount()
                    if (count >= maxNoProgressResponses) {
                        return handleNoProgressOrThrow(
                            stage = "no_progress_cap",
                            detail = "Received $count consecutive SABR responses with zero new media",
                        )
                    }
                    controlFollowups++
                    sleepCancellable(NO_PROGRESS_RETRY_DELAY_MS, expectedGeneration, isCanceled)
                    continue
                }
                PostRoundOutcome.CANCELED -> return SabrFetchStepOutcome.CANCELED
            }
        }
    }

    private fun executeSinglePostWithRetries(
        expectedGeneration: Long,
        playbackPositionMs: Long,
        playbackSpeed: Float,
        sink: SabrSegmentSink,
        isCanceled: () -> Boolean,
    ): PostRoundOutcome {
        var attempt = 0
        while (true) {
            if (isAborted(expectedGeneration, isCanceled)) return PostRoundOutcome.CANCELED
            attempt++
            try {
                return executeSinglePostOnce(
                    expectedGeneration = expectedGeneration,
                    playbackPositionMs = playbackPositionMs,
                    playbackSpeed = playbackSpeed,
                    sink = sink,
                    isCanceled = isCanceled,
                )
            } catch (canceled: InterruptedIOException) {
                if (isAborted(expectedGeneration, isCanceled)) return PostRoundOutcome.CANCELED
                if (attempt > maxTransientRetries) {
                    throw SabrSessionException(
                        kind = SabrErrorKind.NETWORK_ERROR,
                        correlationId = correlationId,
                        stage = "http_io",
                        detail = "SABR request interrupted/timed out after $attempt attempts",
                        cause = canceled,
                    )
                }
                sleepCancellable(retryBackoffMs(attempt), expectedGeneration, isCanceled)
            } catch (sabrEx: SabrSessionException) {
                if (!sabrEx.isRetryable || attempt > maxTransientRetries) throw sabrEx
                val scheduledWait = state.remainingBackoffMs()
                sleepCancellable(
                    delayMs = if (scheduledWait > 0L) scheduledWait else retryBackoffMs(attempt),
                    expectedGeneration = expectedGeneration,
                    isCanceled = isCanceled,
                )
            } catch (error: Exception) {
                if (isAborted(expectedGeneration, isCanceled)) return PostRoundOutcome.CANCELED
                if (!SabrOutboundSecurity.isRetryableTransportError(error) || attempt > maxTransientRetries) {
                    throw security.mapFatalThrowable(error, stage = "http_post")
                }
                sleepCancellable(retryBackoffMs(attempt), expectedGeneration, isCanceled)
            }
        }
    }

    private fun executeSinglePostOnce(
        expectedGeneration: Long,
        playbackPositionMs: Long,
        playbackSpeed: Float,
        sink: SabrSegmentSink,
        isCanceled: () -> Boolean,
    ): PostRoundOutcome {
        val snapshot = state.buildOutboundRequestSnapshot(
            playbackPositionMs = playbackPositionMs,
            playbackSpeed = playbackSpeed,
        )
        val requestBuilder = Request.Builder()
            .url(snapshot.url)
            .post(snapshot.body.toRequestBody(PROTOBUF_MEDIA_TYPE))
        for ((name, value) in snapshot.headers) {
            if (name.isNotBlank()) requestBuilder.header(name, value)
        }

        val call = sabrClient.newCall(requestBuilder.build())
        activeCall.set(call)
        if (isAborted(expectedGeneration, isCanceled)) {
            activeCall.compareAndSet(call, null)
            call.cancel()
            return PostRoundOutcome.CANCELED
        }

        try {
            call.execute().use { response ->
                val code = response.code
                if (code in HTTP_REDIRECT_CODES) {
                    val location = response.header("Location")?.trim()
                    if (location.isNullOrEmpty()) {
                        throw SabrSessionException(
                            kind = SabrErrorKind.PROTOCOL_ERROR,
                            correlationId = correlationId,
                            stage = "http_redirect",
                            httpStatus = code,
                            detail = "HTTP $code redirect missing Location header",
                        )
                    }
                    applyValidatedRedirect(location, snapshot.url, stage = "http_redirect")
                    return PostRoundOutcome.CONTROL_CONTINUE
                }

                if (code == 401) {
                    logEvent(PluginLogLevel.ERROR, "sabr_error", "SABR HTTP 401 unauthorized cid=$correlationId")
                    throw SabrSessionException(
                        kind = SabrErrorKind.AUTH_DENIED,
                        correlationId = correlationId,
                        stage = "http_status",
                        httpStatus = code,
                        mappedPluginErrorCode = null,
                        detail = "Media endpoint did not authorize SABR request (HTTP 401)",
                    )
                }

                if (code == 403 || code == 410) {
                    if (state.canReloadAfterHttp403Or410(hasReloader = reloader != null)) {
                        performCoalescedReload(
                            expectedGeneration = expectedGeneration,
                            positionMs = state.effectivePositionForReload(playbackPositionMs),
                            reloadContextBase64 = null,
                            reloadToken = null,
                            reason = "http_$code",
                            isCanceled = isCanceled,
                        )
                        return PostRoundOutcome.CONTROL_CONTINUE
                    }
                    logEvent(
                        PluginLogLevel.ERROR,
                        "sabr_error",
                        "SABR HTTP $code ${if (code == 410) "expired" else "access denied"} cid=$correlationId",
                    )
                    throw SabrSessionException(
                        kind = if (code == 410) SabrErrorKind.SESSION_EXPIRED else SabrErrorKind.ACCESS_DENIED,
                        correlationId = correlationId,
                        stage = "http_status",
                        httpStatus = code,
                        mappedPluginErrorCode = null,
                        detail = "SABR media endpoint rejected request with HTTP $code",
                    )
                }

                if (code == 429 || code == 408 || code in 500..599) {
                    val retryAfterMs = httpRetryAfterMillis(response.header("Retry-After"))
                    if (retryAfterMs != null && retryAfterMs > maxBackoffMs) {
                        throw SabrSessionException(
                            kind = SabrErrorKind.RATE_LIMITED,
                            correlationId = correlationId,
                            stage = "http_status",
                            httpStatus = code,
                            detail = "Server Retry-After (${retryAfterMs}ms) exceeds max backoff",
                        )
                    }
                    if (retryAfterMs != null && retryAfterMs > 0L) {
                        state.scheduleBackoff(retryAfterMs)
                    }
                    throw SabrSessionException(
                        kind = if (code == 429) SabrErrorKind.RATE_LIMITED else SabrErrorKind.NETWORK_ERROR,
                        correlationId = correlationId,
                        stage = "http_status",
                        httpStatus = code,
                        isRetryable = true,
                        detail = "Retryable SABR HTTP status $code",
                    )
                }

                if (code !in 200..299) {
                    throw SabrSessionException(
                        kind = SabrErrorKind.PROTOCOL_ERROR,
                        correlationId = correlationId,
                        stage = "http_status",
                        httpStatus = code,
                        detail = "Unexpected SABR HTTP status $code",
                    )
                }

                val contentType = response.header("Content-Type")
                    ?.substringBefore(';')
                    ?.trim()
                    ?.lowercase(Locale.ROOT)
                    .orEmpty()
                if (contentType != SabrSessionState.UMP_CONTENT_TYPE) {
                    throw SabrSessionException(
                        kind = SabrErrorKind.PROTOCOL_ERROR,
                        correlationId = correlationId,
                        stage = "content_type",
                        httpStatus = code,
                        detail = "Unexpected SABR Content-Type '$contentType'",
                    )
                }

                val body = response.body
                val round = umpHandler.processStream(
                    input = body.byteStream(),
                    sink = sink,
                    isAborted = { isAborted(expectedGeneration, isCanceled) },
                )
                if (round.canceled) return PostRoundOutcome.CANCELED

                round.pendingRedirectUrl?.let { rawRedirect ->
                    applyValidatedRedirect(rawRedirect, state.currentStreamingUrl, stage = "sabr_redirect")
                }
                round.pendingReloadContext?.let { reloadCtx ->
                    performCoalescedReload(
                        expectedGeneration = expectedGeneration,
                        positionMs = state.effectivePositionForReload(playbackPositionMs),
                        reloadContextBase64 = reloadCtx.rawBase64,
                        reloadToken = reloadCtx.token,
                        reason = "sabr_reload_part",
                        isCanceled = isCanceled,
                    )
                }

                return when {
                    round.sawEndOfTrack || state.isProtocolEofReached -> {
                        if (round.deliveredAnyMedia) PostRoundOutcome.DELIVERED_MEDIA else PostRoundOutcome.END_OF_STREAM
                    }
                    round.deliveredAnyMedia -> PostRoundOutcome.DELIVERED_MEDIA
                    round.sawControlUpdate -> PostRoundOutcome.CONTROL_CONTINUE
                    else -> PostRoundOutcome.NO_PROGRESS
                }
            }
        } finally {
            activeCall.compareAndSet(call, null)
        }
    }

    private fun applyValidatedRedirect(rawTargetUrl: String, baseUrl: HttpUrl, stage: String) {
        val resolvedTarget = baseUrl.resolve(rawTargetUrl.trim())
            ?: throw SabrSessionException(
                kind = SabrErrorKind.REDIRECT_BLOCKED,
                correlationId = correlationId,
                stage = stage,
                detail = "Malformed SABR redirect URL",
            )
        val validated = security.validateOutboundUrl(
            rawUrl = resolvedTarget.toString(),
            stage = stage,
            isRedirect = true,
        )
        val outcome = state.applyValidatedRedirect(validated, security, stage)
        logEvent(
            level = PluginLogLevel.INFO,
            event = "sabr_redirect",
            message = "Followed SABR redirect cid=$correlationId hop=${outcome.hopCount} sameOrigin=${outcome.sameOrigin}",
        )
    }

    private fun performCoalescedReload(
        expectedGeneration: Long,
        positionMs: Long,
        reloadContextBase64: String?,
        reloadToken: String?,
        reason: String,
        isCanceled: () -> Boolean,
    ) {
        val activeReloader = reloader ?: throw SabrSessionException(
            kind = SabrErrorKind.SESSION_EXPIRED,
            correlationId = correlationId,
            stage = "reload",
            detail = "SABR reload requested ($reason) without reload handler",
        )

        synchronized(reloadLock) {
            if (isAborted(expectedGeneration, isCanceled)) return
            val attemptNum = state.reserveReloadAttempt()
            logEvent(
                level = PluginLogLevel.INFO,
                event = "sabr_reload",
                message = "Reloading SABR session cid=$correlationId reason=$reason attempt=$attemptNum",
                detail = "positionMs=$positionMs hasReloadContext=${!reloadContextBase64.isNullOrBlank()}",
            )

            val refreshed = try {
                runBlocking {
                    activeReloader.reload(
                        positionMs = positionMs,
                        reloadContextBase64 = reloadContextBase64,
                        reloadToken = reloadToken,
                        correlationId = correlationId,
                    )
                }
            } catch (cancel: CancellationException) {
                throw InterruptedIOException("SABR reload canceled").apply { initCause(cancel) }
            } catch (error: Exception) {
                throw security.mapReloadFailure(error)
            } ?: throw SabrSessionException(
                kind = SabrErrorKind.RELOAD_FAILED,
                correlationId = correlationId,
                stage = "reload",
                detail = "Plugin reload returned null stream",
            )

            if (isAborted(expectedGeneration, isCanceled)) return

            val validated = security.validateLaunchConfig(
                resolved = refreshed,
                stagePrefix = "reload",
                failureKindOnInvalid = SabrErrorKind.RELOAD_FAILED,
            )
            state.applyReloadedConfig(validated)
        }
    }

    private fun handleNoProgressOrThrow(stage: String, detail: String): SabrFetchStepOutcome {
        if (state.isNearEndOfKnownDuration()) {
            state.markProtocolEof()
            return SabrFetchStepOutcome.END_OF_STREAM
        }
        logEvent(PluginLogLevel.ERROR, "sabr_error", "SABR no-progress abort cid=$correlationId stage=$stage")
        throw SabrSessionException(
            kind = SabrErrorKind.NO_PROGRESS,
            correlationId = correlationId,
            stage = stage,
            detail = detail,
        )
    }

    private fun waitForScheduledBackoff(expectedGeneration: Long, isCanceled: () -> Boolean) {
        val waitMs = state.remainingBackoffMs()
        if (waitMs > 0L) {
            sleepCancellable(waitMs, expectedGeneration, isCanceled)
        }
    }

    private fun sleepCancellable(
        delayMs: Long,
        expectedGeneration: Long,
        isCanceled: () -> Boolean,
    ) {
        if (delayMs <= 0L) return
        val deadline = elapsedMsProvider() + delayMs
        sleepLock.withLock {
            while (!isAborted(expectedGeneration, isCanceled)) {
                val remaining = deadline - elapsedMsProvider()
                if (remaining <= 0L) break
                try {
                    sleepCondition.await(minOf(remaining, 100L), TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("SABR backoff wait interrupted").apply { initCause(e) }
                }
            }
        }
    }

    private fun isAborted(expectedGeneration: Long, isCanceled: () -> Boolean): Boolean =
        released.get() || generation.get() != expectedGeneration || isCanceled() || Thread.currentThread().isInterrupted

    private fun retryBackoffMs(attempt: Int): Long {
        val idx = (attempt - 1).coerceIn(0, RETRY_BACKOFF_DELAYS_MS.lastIndex)
        return RETRY_BACKOFF_DELAYS_MS[idx]
    }

    private fun logEvent(
        level: PluginLogLevel,
        event: String,
        message: String,
        detail: String? = null,
    ) {
        diagnosticLogger.log(
            level = level,
            category = PluginLogCategory.PLAYBACK,
            pluginId = serverId.pluginIdOrNull,
            event = event,
            message = message,
            detail = detail,
        )
    }

    companion object {
        private val PROTOBUF_MEDIA_TYPE = SabrSessionState.PROTOBUF_CONTENT_TYPE.toMediaType()
        private val HTTP_REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val RETRY_BACKOFF_DELAYS_MS = longArrayOf(500L, 1_000L, 2_000L, 4_000L)

        const val DEFAULT_MAX_TRANSIENT_RETRIES: Int = 4
        const val DEFAULT_MAX_REDIRECTS: Int = 5
        const val DEFAULT_MAX_RELOADS_PER_SESSION: Int = 3
        const val DEFAULT_MAX_NO_PROGRESS_RESPONSES: Int = 5
        const val DEFAULT_MAX_CONTROL_FOLLOWUPS_PER_STEP: Int = 6
        const val DEFAULT_MAX_BACKOFF_MS: Long = 60_000L

        private const val NO_PROGRESS_RETRY_DELAY_MS: Long = 250L

        fun newCorrelationId(): String =
            "sabr-${UUID.randomUUID().toString().replace("-", "").take(8)}"
    }
}
