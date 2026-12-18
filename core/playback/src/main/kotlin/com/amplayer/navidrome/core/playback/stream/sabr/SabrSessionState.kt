package com.amplayer.navidrome.core.playback.stream.sabr

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import java.util.TreeMap
import okhttp3.HttpUrl

internal data class SabrOutboundRequestSnapshot(
    val url: HttpUrl,
    val headers: Map<String, String>,
    val body: ByteArray,
)

internal data class SabrFormatInitUpdate(
    val formatId: SabrFormatId,
    val durationMs: Long,
    val endSegmentNum: Long,
    val mimeType: String?,
)

internal data class SabrRedirectOutcome(
    val hopCount: Int,
    val sameOrigin: Boolean,
)

/**
 * Thread-safe, per-playback-instance SABR v1 VoD audio protocol state machine.
 *
 * Purely manages mutable session state (`bufferedRanges`, `initializedFormatIds`, `requestNumber`,
 * `playbackCookie`, `sabrContexts`, `activeSabrContextTypes`, active URL/headers, redirect/reload
 * counters, bandwidth EWMA, backoff schedule) without performing any network I/O.
 */
internal class SabrSessionState(
    private val serverId: ServerId,
    private val correlationId: String,
    private val selectedTrack: SabrSelectedAudioTrack,
    initialConfig: ValidatedSabrLaunchConfig,
    private val elapsedMsProvider: () -> Long,
    private val maxRedirects: Int,
    private val maxReloadsPerSession: Int,
    private val maxBackoffMs: Long,
) {
    private data class TrackedSegmentSpan(
        val segmentNumber: Int,
        val startTimeMs: Long,
        val durationMs: Long,
    ) {
        val endTimeMs: Long get() = startTimeMs + durationMs
    }

    private val lock = Any()

    // Mutable session configuration (updated atomically on reload/redirect).
    private var videoId: String = initialConfig.videoId
    private var streamingUrl: HttpUrl = initialConfig.streamingUrl
    private var activeHeaders: Map<String, String> = initialConfig.activeHeaders
    private var ustreamerConfigBytes: ByteArray = initialConfig.ustreamerConfigBytes
    private var poTokenBytes: ByteArray? = initialConfig.poTokenBytes
    private var expiresAtMs: Long? = initialConfig.expiresAtMs
    private var clientInfoProto: SabrClientInfoProto = initialConfig.clientInfoProto

    // Mutable SABR protocol state.
    private var requestNumber: Int = 0
    private var playbackCookie: ByteArray? = initialConfig.initialPlaybackCookie
    private val sabrContexts = LinkedHashMap<Int, ByteArray>()
    private val activeSabrContextTypes = LinkedHashSet<Int>()
    private var nextPolicy: SabrNextRequestPolicy? = null
    private var nextAllowedRequestElapsedMs: Long = 0L

    private var activeFormatId: SabrFormatId = selectedTrack.formatId
    private var formatMetadataReceived: Boolean = false
    private var initSegmentDelivered: Boolean = false
    private var lastInitSegmentHash: Int? = null
    private var endSegmentNum: Long = 0L
    private var confirmedDurationMs: Long =
        initialConfig.durationMs ?: selectedTrack.format.approxDurationMs ?: 0L
    private var protocolEofReached: Boolean = false

    private val trackedSegments = TreeMap<Int, TrackedSegmentSpan>()
    private var bufferedEndMs: Long = 0L
    private var lastRequestedPlayerTimeMs: Long = 0L
    private val sessionStartElapsedMs: Long = elapsedMsProvider()
    private var lastSeekElapsedMs: Long = sessionStartElapsedMs
    private var lastActionElapsedMs: Long = sessionStartElapsedMs
    private var bandwidthEstimateBytesPerSec: Long = INITIAL_BANDWIDTH_ESTIMATE_BPS

    // Bounded redirect/reload/no-progress counters.
    private var redirectHopCount: Int = 0
    private val visitedRedirectUrls = LinkedHashSet<String>()
    private var reloadsUsed: Int = 0
    private var reloadedWithoutMediaAfter403: Boolean = false
    private var consecutiveNoProgressCount: Int = 0
    private var pendingAttestationCount: Int = 0
    private var totalSegmentsDelivered: Int = 0
    private var totalRequestsSent: Int = 0

    init {
        seedInitialContextsLocked(initialConfig.initialContexts)
    }

    val isProtocolEofReached: Boolean
        get() = synchronized(lock) { protocolEofReached }

    val knownDurationMs: Long
        get() = synchronized(lock) { confirmedDurationMs }

    val bufferedEndPositionMs: Long
        get() = synchronized(lock) { bufferedEndMs }

    val currentStreamingUrl: HttpUrl
        get() = synchronized(lock) { streamingUrl }

    fun isProactivelyExpired(nowEpochMs: Long): Boolean = synchronized(lock) {
        val exp = expiresAtMs
        exp != null && nowEpochMs >= exp
    }

    fun remainingBackoffMs(): Long = synchronized(lock) {
        (nextAllowedRequestElapsedMs - elapsedMsProvider()).coerceAtLeast(0L)
    }

    fun scheduleBackoff(delayMs: Long) {
        synchronized(lock) { scheduleBackoffLocked(delayMs) }
    }

    fun effectivePositionForReload(playbackPositionMs: Long): Long = synchronized(lock) {
        maxOf(playbackPositionMs.coerceAtLeast(0L), lastRequestedPlayerTimeMs.coerceAtLeast(0L))
    }

    fun resetNoProgressCount() {
        synchronized(lock) { consecutiveNoProgressCount = 0 }
    }

    fun incrementNoProgressCount(): Int = synchronized(lock) { ++consecutiveNoProgressCount }

    fun markProtocolEof() {
        synchronized(lock) { protocolEofReached = true }
    }

    fun isNearEndOfKnownDuration(): Boolean = synchronized(lock) {
        initSegmentDelivered &&
            totalSegmentsDelivered > 0 &&
            confirmedDurationMs > 0L &&
            bufferedEndMs >= confirmedDurationMs - EOF_DURATION_TOLERANCE_MS
    }

    fun canReloadAfterHttp403Or410(hasReloader: Boolean): Boolean = synchronized(lock) {
        if (!hasReloader || reloadedWithoutMediaAfter403 || reloadsUsed >= maxReloadsPerSession) {
            return@synchronized false
        }
        reloadedWithoutMediaAfter403 = true
        true
    }

    fun reserveReloadAttempt(): Int = synchronized(lock) {
        if (reloadsUsed >= maxReloadsPerSession) {
            throw SabrSessionException(
                kind = SabrErrorKind.RELOAD_FAILED,
                correlationId = correlationId,
                stage = "reload",
                detail = "Exceeded max SABR session reloads ($maxReloadsPerSession)",
            )
        }
        ++reloadsUsed
    }

    fun resetForOutOfRangeSeek(targetPositionMs: Long) {
        val safeTargetMs = targetPositionMs.coerceAtLeast(0L)
        synchronized(lock) {
            trackedSegments.clear()
            bufferedEndMs = safeTargetMs
            lastRequestedPlayerTimeMs = safeTargetMs
            protocolEofReached = false
            consecutiveNoProgressCount = 0
            lastSeekElapsedMs = elapsedMsProvider()
            lastActionElapsedMs = lastSeekElapsedMs
        }
    }

    fun updateBandwidthEstimate(bytes: Long, elapsedMs: Long) {
        if (bytes <= 0L || elapsedMs <= 0L) return
        val sampleBps = (bytes * 1_000L) / elapsedMs
        if (sampleBps <= 0L) return
        synchronized(lock) {
            bandwidthEstimateBytesPerSec = ((bandwidthEstimateBytesPerSec * 7L) + (sampleBps * 3L)) / 10L
        }
    }

    fun matchesSelectedTrackForVideo(incomingVideoId: String, candidate: SabrFormatId): Boolean {
        val currentVid = synchronized(lock) { videoId }
        if (currentVid.isNotEmpty() && incomingVideoId.isNotEmpty() && incomingVideoId != currentVid) {
            return false
        }
        if (candidate.itag != selectedTrack.format.itag) return false
        val selectedXtags = selectedTrack.format.xtags
        return if (selectedXtags.isEmpty()) {
            candidate.xtags.isEmpty()
        } else {
            candidate.xtags.isEmpty() || candidate.xtags == selectedXtags
        }
    }

    fun isMediaSegmentAlreadyTracked(segmentNum: Int): Boolean =
        segmentNum > 0 && synchronized(lock) { trackedSegments.containsKey(segmentNum) }

    fun applyFormatInitMetadata(meta: SabrFormatInitMetadata): SabrFormatInitUpdate? {
        val incomingFormatId = meta.formatId ?: return null
        if (!matchesSelectedTrackForVideo(meta.videoId, incomingFormatId)) return null
        val resolvedDurationMs = meta.effectiveDurationMs()
        synchronized(lock) {
            activeFormatId = incomingFormatId
            formatMetadataReceived = true
            if (meta.endSegmentNum > 0L) {
                endSegmentNum = meta.endSegmentNum
            }
            if (resolvedDurationMs > 0L) {
                confirmedDurationMs = resolvedDurationMs
            }
        }
        return SabrFormatInitUpdate(
            formatId = incomingFormatId,
            durationMs = resolvedDurationMs,
            endSegmentNum = meta.endSegmentNum,
            mimeType = meta.mimeType.takeIf { it.isNotBlank() },
        )
    }

    /**
     * Records init segment delivery and returns `true` only if this is the first or a changed
     * init segment (duplicate init segments do not count as media progress).
     */
    fun recordInitSegmentDelivered(header: SabrMediaHeader, segmentBytes: ByteArray): Boolean {
        val contentHash = segmentBytes.contentHashCode()
        return synchronized(lock) {
            val isNewInit = !initSegmentDelivered || lastInitSegmentHash != contentHash
            initSegmentDelivered = true
            lastInitSegmentHash = contentHash
            if (!formatMetadataReceived) {
                activeFormatId = header.effectiveFormatId()
            }
            isNewInit
        }
    }

    fun recordMediaSegmentDelivered(header: SabrMediaHeader) {
        val segNum = header.segmentNum.takeIf { it > 0 } ?: 1
        val startMs = header.effectiveStartMs()
        val durationMs = header.effectiveDurationMs()
        synchronized(lock) {
            totalSegmentsDelivered++
            reloadedWithoutMediaAfter403 = false
            val span = TrackedSegmentSpan(
                segmentNumber = segNum,
                startTimeMs = startMs,
                durationMs = durationMs,
            )
            trackedSegments[segNum] = span
            while (trackedSegments.size > MAX_TRACKED_SEGMENTS) {
                trackedSegments.pollFirstEntry()
            }
            val latestEnd = trackedSegments.values.maxOfOrNull { it.endTimeMs } ?: 0L
            if (latestEnd > bufferedEndMs) {
                bufferedEndMs = latestEnd
            }
            if (endSegmentNum > 0L && segNum.toLong() >= endSegmentNum) {
                protocolEofReached = true
            }
        }
    }

    fun applyNextRequestPolicy(policy: SabrNextRequestPolicy) {
        synchronized(lock) {
            nextPolicy = policy
            if (policy.playbackCookie != null && policy.playbackCookie.isNotEmpty()) {
                playbackCookie = policy.playbackCookie.copyOf()
            }
            if (policy.backoffTimeMs > 0) {
                val backoffMs = policy.backoffTimeMs.toLong()
                if (backoffMs > maxBackoffMs) {
                    throw SabrSessionException(
                        kind = SabrErrorKind.RATE_LIMITED,
                        correlationId = correlationId,
                        stage = "next_request_policy",
                        detail = "NEXT_REQUEST_POLICY backoff (${backoffMs}ms) exceeds cap",
                    )
                }
                scheduleBackoffLocked(backoffMs)
            }
        }
    }

    fun applyContextUpdate(update: SabrContextUpdateProto): Boolean {
        val type = update.type ?: return false
        if (update.value.isEmpty()) return false
        synchronized(lock) {
            val keepExisting = update.writePolicy == SabrContextWritePolicy.KEEP_EXISTING &&
                sabrContexts.containsKey(type)
            if (!keepExisting) {
                if (sabrContexts.size >= MAX_TRACKED_SABR_CONTEXTS && !sabrContexts.containsKey(type)) {
                    sabrContexts.remove(sabrContexts.keys.first())
                }
                sabrContexts[type] = update.value.copyOf()
            }
            if (update.sendByDefault) {
                activeSabrContextTypes.add(type)
            }
        }
        return true
    }

    fun applyContextSendingPolicy(sending: SabrContextSendingPolicyProto) {
        synchronized(lock) {
            for (t in sending.startPolicy) activeSabrContextTypes.add(t)
            for (t in sending.stopPolicy) activeSabrContextTypes.remove(t)
            for (t in sending.discardPolicy) {
                activeSabrContextTypes.remove(t)
                sabrContexts.remove(t)
            }
        }
    }

    fun recordPendingAttestationOrThrow(status: SabrStreamProtectionStatus) {
        val maxAllowed = status.maxRetries
            .takeIf { it > 0 }
            ?.coerceAtMost(MAX_PENDING_ATTESTATION_RETRIES)
            ?: MAX_PENDING_ATTESTATION_RETRIES
        val currentCount = synchronized(lock) { ++pendingAttestationCount }
        if (currentCount > maxAllowed) {
            throw SabrSessionException(
                kind = SabrErrorKind.STREAM_PROTECTION_DENIED,
                correlationId = correlationId,
                stage = "stream_protection",
                protectionStatus = status.status,
                detail = "Stream protection attestation remained pending after $currentCount attempts",
            )
        }
    }

    fun resetPendingAttestation() {
        synchronized(lock) { pendingAttestationCount = 0 }
    }

    fun applyValidatedRedirect(
        validatedUrl: HttpUrl,
        security: SabrOutboundSecurity,
        stage: String,
    ): SabrRedirectOutcome {
        val newOrigin = SabrOutboundSecurity.originKey(validatedUrl)
        return synchronized(lock) {
            if (redirectHopCount >= maxRedirects) {
                throw SabrSessionException(
                    kind = SabrErrorKind.REDIRECT_BLOCKED,
                    correlationId = correlationId,
                    stage = stage,
                    detail = "Exceeded max SABR redirects ($maxRedirects)",
                )
            }
            val canonical = validatedUrl.toString()
            if (!visitedRedirectUrls.add(canonical)) {
                throw SabrSessionException(
                    kind = SabrErrorKind.REDIRECT_BLOCKED,
                    correlationId = correlationId,
                    stage = stage,
                    detail = "Detected SABR redirect loop",
                )
            }
            val sameOrigin = newOrigin == SabrOutboundSecurity.originKey(streamingUrl)
            activeHeaders = security.buildRedirectHeaders(
                currentHeaders = activeHeaders,
                sameOrigin = sameOrigin,
                targetUrl = canonical,
            )
            streamingUrl = validatedUrl
            expiresAtMs = SabrOutboundSecurity.parseExpireQueryParamMs(validatedUrl) ?: expiresAtMs
            redirectHopCount++
            SabrRedirectOutcome(hopCount = redirectHopCount, sameOrigin = sameOrigin)
        }
    }

    fun applyReloadedConfig(validated: ValidatedSabrLaunchConfig) {
        synchronized(lock) {
            videoId = validated.videoId
            streamingUrl = validated.streamingUrl
            activeHeaders = validated.activeHeaders
            ustreamerConfigBytes = validated.ustreamerConfigBytes
            poTokenBytes = validated.poTokenBytes
            expiresAtMs = validated.expiresAtMs
            // Reset server-scoped contexts & playback cookie on reload; preserve reloadedWithoutMediaAfter403
            // until a real media segment succeeds so a post-reload HTTP 403 fails fast.
            sabrContexts.clear()
            activeSabrContextTypes.clear()
            playbackCookie = validated.initialPlaybackCookie
            seedInitialContextsLocked(validated.initialContexts)
            redirectHopCount = 0
            visitedRedirectUrls.clear()
            pendingAttestationCount = 0
            nextAllowedRequestElapsedMs = 0L
            clientInfoProto = validated.clientInfoProto
            // Refresh activeFormatId lastModified if the reloaded manifest includes the same track.
            val matchingFormat = validated.audioFormats.firstOrNull { candidate ->
                candidate.itag == selectedTrack.format.itag && candidate.xtags == selectedTrack.format.xtags
            } ?: validated.audioFormats.firstOrNull { candidate ->
                candidate.itag == selectedTrack.format.itag
            }
            if (matchingFormat != null) {
                activeFormatId = SabrFormatId(
                    itag = matchingFormat.itag,
                    lastModified = matchingFormat.lastModifiedUint64OrNull() ?: activeFormatId.lastModified,
                    xtags = matchingFormat.xtags.ifEmpty { activeFormatId.xtags },
                )
            }
        }
    }

    fun buildOutboundRequestSnapshot(
        playbackPositionMs: Long,
        playbackSpeed: Float,
    ): SabrOutboundRequestSnapshot = synchronized(lock) {
        val nowElapsed = elapsedMsProvider()
        val elapsedWallMs = (nowElapsed - sessionStartElapsedMs).coerceAtLeast(0L)
        val sinceSeekMs = (nowElapsed - lastSeekElapsedMs).coerceAtLeast(0L)
        val sinceActionMs = (nowElapsed - lastActionElapsedMs).coerceAtLeast(0L)

        // Advance player_time_ms to max(playbackPositionMs, bufferedEndMs) so the SABR server
        // delivers subsequent segments whenever ExoPlayer's DefaultLoadControl pulls.
        val effectivePlayerTimeMs = maxOf(
            playbackPositionMs.coerceAtLeast(0L),
            bufferedEndMs.coerceAtLeast(0L),
        )
        lastRequestedPlayerTimeMs = effectivePlayerTimeMs

        val initFormatIds = if (initSegmentDelivered) listOf(activeFormatId) else emptyList()
        val bufferedRanges = buildBufferedRangesLocked()

        val activeContexts = ArrayList<SabrContextProto>(sabrContexts.size)
        val unsentContexts = ArrayList<Int>(sabrContexts.size)
        for ((type, value) in sabrContexts) {
            if (type in activeSabrContextTypes) {
                activeContexts.add(SabrContextProto(type = type, value = value))
            } else {
                unsentContexts.add(type)
            }
        }

        val abrState = SabrClientAbrState(
            playerTimeMs = effectivePlayerTimeMs,
            bandwidthEstimateBytesPerSec = bandwidthEstimateBytesPerSec,
            timeSinceLastSeekMs = sinceSeekMs,
            elapsedWallTimeMs = elapsedWallMs,
            timeSinceLastActionMs = sinceActionMs,
            playbackRate = playbackSpeed.coerceIn(0.25f, 4.0f),
            visibility = 2,
            clientViewportIsFlexible = false,
            enabledTrackTypesBitfield = SabrEnabledTrackTypes.AUDIO_ONLY,
            drcEnabled = if (selectedTrack.format.isVb) false else selectedTrack.format.isDrc,
            audioTrackId = selectedTrack.format.audioTrackId,
            enableSabrHostFallback = true,
            enableVoiceBoost = if (selectedTrack.format.isVb) true else null,
            supportsChangeType = false,
            mediaCapabilities = selectedTrack.buildMediaCapabilities(),
        )

        val requestProto = VideoPlaybackAbrRequestProto(
            clientAbrState = abrState,
            initializationFormatIds = initFormatIds,
            bufferedRanges = bufferedRanges,
            videoPlaybackUstreamerConfig = ustreamerConfigBytes,
            selectedAudioFormatIds = listOf(activeFormatId),
            selectedVideoFormatIds = emptyList(),
            selectedCaptionFormatIds = emptyList(),
            streamerContext = SabrStreamerContextProto(
                clientInfo = clientInfoProto,
                poToken = poTokenBytes,
                playbackCookie = playbackCookie,
                sabrContexts = activeContexts,
                unsentSabrContexts = unsentContexts,
            ),
            lastAudioItag = if (initSegmentDelivered) selectedTrack.format.itag else null,
        )

        val rn = requestNumber++
        totalRequestsSent++
        val urlWithRn = streamingUrl.newBuilder()
            .setQueryParameter("rn", rn.toString())
            .build()

        val mergedHeaders = LinkedHashMap<String, String>(activeHeaders.size + 4)
        for ((k, v) in activeHeaders) {
            if (k.isNotBlank()) mergedHeaders[k] = v
        }
        mergedHeaders["Content-Type"] = PROTOBUF_CONTENT_TYPE
        mergedHeaders["Accept"] = UMP_CONTENT_TYPE
        mergedHeaders["Accept-Encoding"] = "identity"
        val guardedHeaders = PluginOutboundUrlGuard.attachInternalServerIdHeader(mergedHeaders, serverId)

        SabrOutboundRequestSnapshot(
            url = urlWithRn,
            headers = guardedHeaders,
            body = requestProto.encode(),
        )
    }

    fun clearAndSummarizeStats(): String = synchronized(lock) {
        sabrContexts.clear()
        activeSabrContextTypes.clear()
        playbackCookie = null
        poTokenBytes = null
        trackedSegments.clear()
        "segments=$totalSegmentsDelivered requests=$totalRequestsSent reloads=$reloadsUsed " +
            "redirects=$redirectHopCount eof=$protocolEofReached"
    }

    private fun buildBufferedRangesLocked(): List<SabrBufferedRange> {
        if (trackedSegments.isEmpty()) return emptyList()
        val first = trackedSegments.firstEntry()?.value ?: return emptyList()
        val last = trackedSegments.lastEntry()?.value ?: return emptyList()
        val durationMs = (last.endTimeMs - first.startTimeMs).coerceAtLeast(0L)
        return listOf(
            SabrBufferedRange(
                formatId = activeFormatId,
                startTimeMs = first.startTimeMs,
                durationMs = durationMs,
                startSegmentIndex = first.segmentNumber,
                endSegmentIndex = last.segmentNumber,
                timeRange = SabrTimeRange(
                    startTicks = first.startTimeMs,
                    durationTicks = durationMs,
                    timescale = 1000,
                ),
            ),
        )
    }

    private fun scheduleBackoffLocked(delayMs: Long) {
        val target = elapsedMsProvider() + delayMs.coerceIn(0L, maxBackoffMs)
        if (target > nextAllowedRequestElapsedMs) {
            nextAllowedRequestElapsedMs = target
        }
    }

    private fun seedInitialContextsLocked(entries: List<ValidatedSabrContextEntry>) {
        for (entry in entries) {
            sabrContexts[entry.type] = entry.value.copyOf()
            if (entry.sendByDefault) {
                activeSabrContextTypes.add(entry.type)
            }
        }
    }

    companion object {
        internal const val PROTOBUF_CONTENT_TYPE: String = "application/x-protobuf"
        internal const val UMP_CONTENT_TYPE: String = "application/vnd.yt-ump"
        private const val MAX_PENDING_ATTESTATION_RETRIES: Int = 3
        private const val MAX_TRACKED_SEGMENTS: Int = 64
        private const val MAX_TRACKED_SABR_CONTEXTS: Int = 32
        private const val INITIAL_BANDWIDTH_ESTIMATE_BPS: Long = 1_000_000L
        private const val EOF_DURATION_TOLERANCE_MS: Long = 1_500L
    }
}
