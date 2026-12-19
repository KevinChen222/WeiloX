package com.amplayer.navidrome.core.playback.stream.sabr

import com.amplayer.navidrome.core.source.PluginLogLevel
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal data class SabrUmpRoundResult(
    val deliveredAnyMedia: Boolean,
    val sawControlUpdate: Boolean,
    val sawEndOfTrack: Boolean,
    val pendingRedirectUrl: String?,
    val pendingReloadContext: SabrReloadPlaybackContext?,
    val canceled: Boolean,
)

/**
 * Pure streaming UMP response processor bridging [UmpStreamParser] to [SabrSessionState] and
 * [SabrSegmentSink].
 *
 * Isolates UMP control-part dispatch, per-segment reassembly (`MEDIA_HEADER` -> `MEDIA` ->
 * `MEDIA_END`), truncated-segment drop safety, and bandwidth measurement from HTTP transport.
 */
internal class SabrUmpResponseHandler(
    private val correlationId: String,
    private val state: SabrSessionState,
    private val elapsedMsProvider: () -> Long,
    private val logEvent: (level: PluginLogLevel, event: String, message: String, detail: String?) -> Unit,
) {
    private class SingleUseByteArrayOutputStream(initialSize: Int) : ByteArrayOutputStream(initialSize) {
        fun takeBytes(): ByteArray = if (count == buf.size) buf else buf.copyOf(count)
    }

    private class PendingSegmentBuffer(
        val header: SabrMediaHeader,
        val expectedLengthBytes: Long,
        val maxBytes: Int,
    ) {
        val out = SingleUseByteArrayOutputStream(
            if (expectedLengthBytes in 1L..maxBytes.toLong()) expectedLengthBytes.toInt() else 16 * 1024,
        )
        var bytesWritten: Long = 0L

        fun append(data: ByteArray, offset: Int, length: Int) {
            bytesWritten += length.toLong()
            if (bytesWritten > maxBytes.toLong()) {
                throw UmpParseException("Pending SABR segment exceeded buffer cap ($maxBytes bytes)")
            }
            out.write(data, offset, length)
        }
    }

    fun processStream(
        input: InputStream,
        sink: SabrSegmentSink,
        isAborted: () -> Boolean,
    ): SabrUmpRoundResult {
        val pendingSegments = HashMap<Int, PendingSegmentBuffer>()
        var deliveredAnyMedia = false
        var sawControlUpdate = false
        var pendingReloadContext: SabrReloadPlaybackContext? = null
        var pendingRedirectUrl: String? = null
        var sawEndOfTrack = false

        val listener = object : UmpPartListener {
            override fun shouldBufferPart(partType: Int): Boolean = when (partType) {
                UmpPartId.MEDIA_HEADER,
                UmpPartId.MEDIA_END,
                UmpPartId.NEXT_REQUEST_POLICY,
                UmpPartId.FORMAT_INITIALIZATION_METADATA,
                UmpPartId.SABR_REDIRECT,
                UmpPartId.SABR_ERROR,
                UmpPartId.SABR_SEEK,
                UmpPartId.RELOAD_PLAYER_RESPONSE,
                UmpPartId.SABR_CONTEXT_UPDATE,
                UmpPartId.STREAM_PROTECTION_STATUS,
                UmpPartId.SABR_CONTEXT_SENDING_POLICY,
                UmpPartId.END_OF_TRACK,
                -> true
                else -> false
            }

            override fun onMediaData(headerId: Int, buffer: ByteArray, offset: Int, length: Int) {
                if (isAborted()) return
                pendingSegments[headerId]?.append(buffer, offset, length)
            }

            override fun onPart(partType: Int, payload: ByteArray) {
                if (isAborted()) return
                when (partType) {
                    UmpPartId.SABR_ERROR -> handleSabrError(payload)
                    UmpPartId.STREAM_PROTECTION_STATUS -> {
                        if (handleStreamProtectionStatus(payload)) {
                            sawControlUpdate = true
                        }
                    }
                    UmpPartId.FORMAT_INITIALIZATION_METADATA -> {
                        val update = state.applyFormatInitMetadata(SabrFormatInitMetadata.decode(payload))
                            ?: return
                        sink.onFormatMetadata(
                            durationMs = update.durationMs,
                            endSegmentNum = update.endSegmentNum,
                            mimeType = update.mimeType,
                        )
                        logEvent(
                            PluginLogLevel.INFO,
                            "sabr_track_init",
                            "SABR format init metadata cid=$correlationId itag=${update.formatId.itag}",
                            "endSegmentNum=${update.endSegmentNum} durationMs=${update.durationMs} mime=${update.mimeType ?: "unknown"}",
                        )
                    }
                    UmpPartId.MEDIA_HEADER -> handleMediaHeader(SabrMediaHeader.decode(payload), pendingSegments)
                    UmpPartId.MEDIA_END -> {
                        if (payload.isEmpty()) {
                            throw UmpParseException("Empty MEDIA_END part missing leading headerId byte")
                        }
                        val headerId = payload[0].toInt() and 0xFF
                        if (handleMediaEnd(headerId, pendingSegments, sink)) {
                            deliveredAnyMedia = true
                        }
                    }
                    UmpPartId.NEXT_REQUEST_POLICY -> {
                        state.applyNextRequestPolicy(SabrNextRequestPolicy.decode(payload))
                    }
                    UmpPartId.SABR_REDIRECT -> {
                        val redirect = SabrRedirectProto.decode(payload)
                        if (redirect.url.isNotBlank()) {
                            pendingRedirectUrl = redirect.url
                            sawControlUpdate = true
                        }
                    }
                    UmpPartId.RELOAD_PLAYER_RESPONSE -> {
                        pendingReloadContext = SabrReloadPlaybackContext.decode(payload)
                        sawControlUpdate = true
                    }
                    UmpPartId.SABR_CONTEXT_UPDATE -> {
                        if (state.applyContextUpdate(SabrContextUpdateProto.decode(payload))) {
                            sawControlUpdate = true
                        }
                    }
                    UmpPartId.SABR_CONTEXT_SENDING_POLICY -> {
                        state.applyContextSendingPolicy(SabrContextSendingPolicyProto.decode(payload))
                        sawControlUpdate = true
                    }
                    UmpPartId.END_OF_TRACK -> {
                        sawEndOfTrack = true
                        state.markProtocolEof()
                    }
                    UmpPartId.SABR_SEEK -> {
                        // Validate wire framing; VoD seeks are client-driven.
                        SabrSeekProto.decode(payload)
                    }
                }
            }
        }

        val parser = UmpStreamParser(listener = listener)
        val readBuf = ByteArray(STREAM_READ_BUFFER_BYTES)
        var isFirstChunk = true

        while (true) {
            if (isAborted()) {
                return SabrUmpRoundResult(
                    deliveredAnyMedia = deliveredAnyMedia,
                    sawControlUpdate = sawControlUpdate,
                    sawEndOfTrack = sawEndOfTrack,
                    pendingRedirectUrl = null,
                    pendingReloadContext = null,
                    canceled = true,
                )
            }
            val chunkStartMs = elapsedMsProvider()
            val read = input.read(readBuf)
            if (read < 0) break
            if (read == 0) continue

            if (!isFirstChunk) {
                val chunkElapsedMs = (elapsedMsProvider() - chunkStartMs).coerceAtLeast(1L)
                state.updateBandwidthEstimate(read.toLong(), chunkElapsedMs)
            }
            isFirstChunk = false

            parser.feed(readBuf, 0, read)
        }

        if (isAborted()) {
            return SabrUmpRoundResult(
                deliveredAnyMedia = deliveredAnyMedia,
                sawControlUpdate = sawControlUpdate,
                sawEndOfTrack = sawEndOfTrack,
                pendingRedirectUrl = null,
                pendingReloadContext = null,
                canceled = true,
            )
        }
        parser.finish()

        return SabrUmpRoundResult(
            deliveredAnyMedia = deliveredAnyMedia,
            sawControlUpdate = sawControlUpdate,
            sawEndOfTrack = sawEndOfTrack,
            pendingRedirectUrl = pendingRedirectUrl,
            pendingReloadContext = pendingReloadContext,
            canceled = false,
        )
    }

    private fun handleSabrError(payload: ByteArray): Nothing {
        val err = SabrErrorProto.decode(payload)
        logEvent(
            PluginLogLevel.ERROR,
            "sabr_error",
            "Received SABR_ERROR cid=$correlationId type=${err.type} code=${err.code}",
            null,
        )
        throw SabrSessionException(
            kind = SabrOutboundSecurity.classifySabrErrorKind(err),
            correlationId = correlationId,
            stage = "sabr_error",
            sabrErrorType = err.type.takeIf { it.isNotBlank() },
            sabrErrorCode = err.code,
            detail = "Server sent SABR_ERROR",
        )
    }

    private fun handleStreamProtectionStatus(payload: ByteArray): Boolean {
        val status = SabrStreamProtectionStatus.decode(payload)
        logEvent(
            if (status.status == SabrProtectionStatusCode.OK) PluginLogLevel.DEBUG else PluginLogLevel.WARN,
            "sabr_protection_status",
            "SABR protection status=${status.status} maxRetries=${status.maxRetries} cid=$correlationId",
            null,
        )
        return when (status.status) {
            SabrProtectionStatusCode.ATTESTATION_REQUIRED -> throw SabrSessionException(
                kind = SabrErrorKind.STREAM_PROTECTION_DENIED,
                correlationId = correlationId,
                stage = "stream_protection",
                protectionStatus = status.status,
                detail = "Upstream requires stream protection attestation",
            )
            SabrProtectionStatusCode.ATTESTATION_PENDING -> {
                state.recordPendingAttestationOrThrow(status)
                true
            }
            SabrProtectionStatusCode.OK -> {
                state.resetPendingAttestation()
                false
            }
            else -> false
        }
    }

    private fun handleMediaHeader(
        header: SabrMediaHeader,
        pendingSegments: MutableMap<Int, PendingSegmentBuffer>,
    ) {
        if (!state.matchesSelectedTrackForVideo(header.videoId, header.effectiveFormatId())) return
        if (!header.isInitializationSegment && state.isMediaSegmentAlreadyTracked(header.segmentNum)) return
        if (pendingSegments.size >= MAX_CONCURRENT_PENDING_SEGMENTS && !pendingSegments.containsKey(header.headerId)) {
            throw UmpParseException("Too many concurrent pending SABR segments (${pendingSegments.size})")
        }
        pendingSegments[header.headerId] = PendingSegmentBuffer(
            header = header,
            expectedLengthBytes = header.segmentLengthBytes,
            maxBytes = MAX_SINGLE_SEGMENT_BYTES,
        )
    }

    private fun handleMediaEnd(
        headerId: Int,
        pendingSegments: MutableMap<Int, PendingSegmentBuffer>,
        sink: SabrSegmentSink,
    ): Boolean {
        val pending = pendingSegments.remove(headerId) ?: return false
        val expectedLen = pending.expectedLengthBytes
        if (expectedLen > 0L && pending.bytesWritten != expectedLen) {
            // Incomplete segment: discard without advancing bufferedRanges so next request retries it.
            logEvent(
                PluginLogLevel.WARN,
                "sabr_partial_segment_dropped",
                "Dropped incomplete SABR segment cid=$correlationId seg=${pending.header.segmentNum}",
                "expected=$expectedLen received=${pending.bytesWritten}",
            )
            return false
        }

        val segmentBytes = pending.out.takeBytes()
        val header = pending.header
        if (header.isInitializationSegment) {
            sink.onInitSegment(segmentBytes, header.compressionType)
            return state.recordInitSegmentDelivered(header, segmentBytes)
        }

        sink.onMediaSegment(header, segmentBytes, header.compressionType)
        state.recordMediaSegmentDelivered(header)
        return true
    }

    companion object {
        private const val MAX_CONCURRENT_PENDING_SEGMENTS: Int = 32
        private const val MAX_SINGLE_SEGMENT_BYTES: Int = 16 * 1024 * 1024 // 16 MiB
        private const val STREAM_READ_BUFFER_BYTES: Int = 16 * 1024
    }
}
