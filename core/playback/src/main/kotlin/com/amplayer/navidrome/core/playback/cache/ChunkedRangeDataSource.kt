package com.amplayer.navidrome.core.playback.cache

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import java.io.IOException

/**
 * Bounded-Range HTTP [DataSource] wrapper for progressive plugin streams.
 *
 * Splits open-ended or large `GET` reads into sequential `Range: bytes=start-(start + chunkSize - 1)`
 * requests (default `1 MiB`) over the underlying pooled OkHttp connection to mitigate per-request
 * CDN bandwidth throttling, while exposing a single logical transfer to Media3's `ProgressiveMediaSource`,
 * `CacheDataSource` (`SimpleCache`), extractors, and `TransferListener`s.
 *
 * Seamless fallback guarantees:
 * - If the origin honors `Range` (`206 Partial Content` with valid `Content-Range: bytes start-end/total`),
 *   `open()` returns the full remaining length (`total - start`) so `SimpleCache` records the exact
 *   `ContentMetadata` length and seeking works at any byte offset.
 * - If the origin ignores `Range` (`200 OK` without `Content-Range`), reports an unknown total (`*`),
 *   or returns `416`/`501` for an unbounded start-of-file request, chunking is disabled and the stream
 *   continues seamlessly via a standard unbounded `GET` (reusing the already-open body when the whole
 *   payload fit within the first chunk).
 * - HTTP `403`/`410` responses propagate unmodified so [StreamResolvingDataSourceFactory] triggers its
 *   single-shot URL re-resolution.
 */
@UnstableApi
internal class ChunkedRangeDataSource(
    private val delegateFactory: DataSource.Factory,
    private val chunkSizeBytes: Long = ResolvedStreamMedia.DEFAULT_CHUNKED_RANGE_BYTES,
    private val onChunkingUnsupported: (() -> Unit)? = null,
) : BaseDataSource(/* isNetwork = */ true) {

    private var delegate: DataSource? = null
    private var originalSpec: DataSpec? = null
    private var openedUri: Uri? = null
    private var initialResponseHeaders: Map<String, List<String>> = emptyMap()
    private var chunkingActive: Boolean = false
    private var currentPosition: Long = 0L
    private var endExclusive: Long = C.LENGTH_UNSET.toLong()
    private var currentChunkBytesRead: Long = 0L
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        close()
        originalSpec = dataSpec
        transferInitializing(dataSpec)

        val shouldAttemptChunking = dataSpec.httpMethod == DataSpec.HTTP_METHOD_GET &&
            !hasExplicitRangeHeader(dataSpec.httpRequestHeaders) &&
            chunkSizeBytes > 0L &&
            (dataSpec.length == C.LENGTH_UNSET.toLong() || dataSpec.length > chunkSizeBytes)

        if (!shouldAttemptChunking) {
            return openUnboundedDelegate(dataSpec)
        }

        val firstChunkLen = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
            chunkSizeBytes
        } else {
            minOf(chunkSizeBytes, dataSpec.length)
        }
        val firstChunkSpec = dataSpec.buildUpon()
            .setPosition(dataSpec.position)
            .setLength(firstChunkLen)
            .build()

        val firstDelegate = delegateFactory.createDataSource()
        val openedLen = try {
            firstDelegate.open(firstChunkSpec)
        } catch (httpErr: HttpDataSource.InvalidResponseCodeException) {
            runCatching { firstDelegate.close() }
            val canFallbackUnbounded =
                (httpErr.responseCode == 416 && dataSpec.position == 0L && dataSpec.length == C.LENGTH_UNSET.toLong()) ||
                    httpErr.responseCode == 501
            if (canFallbackUnbounded) {
                onChunkingUnsupported?.invoke()
                return openUnboundedDelegate(dataSpec)
            }
            throw httpErr
        } catch (t: Throwable) {
            runCatching { firstDelegate.close() }
            throw t
        }

        val headers = firstDelegate.responseHeaders
        val parsedRange = parseContentRange(headers)
        val validForChunking = parsedRange != null &&
            parsedRange.totalLength != null &&
            parsedRange.totalLength > 0L &&
            parsedRange.start == dataSpec.position &&
            parsedRange.end >= parsedRange.start &&
            parsedRange.end < parsedRange.totalLength

        if (validForChunking) {
            val totalLength = parsedRange.totalLength
            val totalRemaining = (totalLength - dataSpec.position).coerceAtLeast(0L)
            val logicalLength = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                totalRemaining
            } else {
                minOf(dataSpec.length, totalRemaining)
            }
            delegate = firstDelegate
            openedUri = dataSpec.uri
            initialResponseHeaders = headers
            chunkingActive = true
            currentPosition = dataSpec.position
            endExclusive = dataSpec.position + logicalLength
            currentChunkBytesRead = 0L
            opened = true
            transferStarted(dataSpec)
            return logicalLength
        }

        // Origin did not return a bounded 206 with known total length (e.g. 200 OK or unknown total).
        onChunkingUnsupported?.invoke()

        // If the origin returned a 206 Content-Range with unknown total (`/*`), its body is only
        // the requested chunk slice, never the full stream -> must reopen unbounded.
        val responseContentLength = parseContentLength(headers)
        val remainingFromContentLength = responseContentLength?.let { (it - dataSpec.position).coerceAtLeast(0L) }
        val fullBodyAlreadyInStream = parsedRange == null && (
            (dataSpec.length != C.LENGTH_UNSET.toLong() && firstChunkLen == dataSpec.length) ||
                (openedLen >= 0L && openedLen < firstChunkLen) ||
                (remainingFromContentLength != null && remainingFromContentLength <= firstChunkLen && openedLen == remainingFromContentLength)
            )

        if (fullBodyAlreadyInStream) {
            delegate = firstDelegate
            openedUri = dataSpec.uri
            initialResponseHeaders = headers
            chunkingActive = false
            opened = true
            transferStarted(dataSpec)
            return openedLen
        }

        // The 200 OK body exceeds firstChunkLen (or has unknown length) and OkHttpDataSource
        // artificially capped bytesToRead to firstChunkLen -> reopen unbounded once.
        runCatching { firstDelegate.close() }
        return openUnboundedDelegate(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!chunkingActive) {
            val read = delegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
            if (read > 0) bytesTransferred(read)
            return read
        }

        while (true) {
            if (currentPosition >= endExclusive) return C.RESULT_END_OF_INPUT
            val maxToRead = minOf(length.toLong(), endExclusive - currentPosition).toInt()
            val read = delegate?.read(buffer, offset, maxToRead) ?: C.RESULT_END_OF_INPUT
            if (read > 0) {
                currentPosition += read
                currentChunkBytesRead += read
                bytesTransferred(read)
                return read
            }
            if (read == 0) return 0

            // Current chunk hit EOF.
            if (currentPosition >= endExclusive) return C.RESULT_END_OF_INPUT
            if (currentChunkBytesRead == 0L) {
                // Guard against empty subsequent chunk infinite loops.
                return C.RESULT_END_OF_INPUT
            }
            openNextChunk()
        }
    }

    override fun getUri(): Uri? = delegate?.uri ?: openedUri

    override fun getResponseHeaders(): Map<String, List<String>> = initialResponseHeaders

    override fun close() {
        val active = delegate
        delegate = null
        originalSpec = null
        openedUri = null
        initialResponseHeaders = emptyMap()
        chunkingActive = false
        currentPosition = 0L
        endExclusive = C.LENGTH_UNSET.toLong()
        currentChunkBytesRead = 0L
        try {
            active?.close()
        } finally {
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    private fun openUnboundedDelegate(dataSpec: DataSpec): Long {
        val source = delegateFactory.createDataSource()
        return try {
            val len = source.open(dataSpec)
            delegate = source
            openedUri = dataSpec.uri
            initialResponseHeaders = source.responseHeaders
            chunkingActive = false
            opened = true
            transferStarted(dataSpec)
            len
        } catch (t: Throwable) {
            runCatching { source.close() }
            throw t
        }
    }

    private fun openNextChunk() {
        val baseSpec = originalSpec
            ?: throw IOException("ChunkedRangeDataSource is closed")
        val remaining = (endExclusive - currentPosition).coerceAtLeast(0L)
        if (remaining <= 0L) return
        val nextLen = minOf(chunkSizeBytes, remaining)
        val nextSpec = baseSpec.buildUpon()
            .setPosition(currentPosition)
            .setLength(nextLen)
            .build()

        val previous = delegate
        delegate = null
        runCatching { previous?.close() }

        val nextSource = delegateFactory.createDataSource()
        try {
            nextSource.open(nextSpec)
            val parsed = parseContentRange(nextSource.responseHeaders)
            if (parsed == null || parsed.start != currentPosition) {
                throw IOException(
                    "Origin did not honor Range header for subsequent chunk at offset=$currentPosition",
                )
            }
            delegate = nextSource
            currentChunkBytesRead = 0L
        } catch (t: Throwable) {
            runCatching { nextSource.close() }
            throw t
        }
    }

    internal data class ParsedContentRange(
        val start: Long,
        val end: Long,
        val totalLength: Long?,
    )

    companion object {
        private val CONTENT_RANGE_REGEX = Regex(
            """(?i)^\s*bytes\s+(\d+)-(\d+)/(\d+|\*)\s*$""",
        )

        private fun hasExplicitRangeHeader(headers: Map<String, String>): Boolean =
            headers.keys.any { it.equals("Range", ignoreCase = true) }

        internal fun parseContentRange(headers: Map<String, List<String>>): ParsedContentRange? {
            val raw = headers.entries.firstOrNull { (k, _) ->
                k.equals("Content-Range", ignoreCase = true)
            }?.value?.firstOrNull() ?: return null
            val match = CONTENT_RANGE_REGEX.matchEntire(raw) ?: return null
            val start = match.groupValues[1].toLongOrNull() ?: return null
            val end = match.groupValues[2].toLongOrNull() ?: return null
            val total = match.groupValues[3].takeUnless { it == "*" }?.toLongOrNull()
            return ParsedContentRange(start = start, end = end, totalLength = total)
        }

        internal fun parseContentLength(headers: Map<String, List<String>>): Long? {
            val raw = headers.entries.firstOrNull { (k, _) ->
                k.equals("Content-Length", ignoreCase = true)
            }?.value?.firstOrNull()?.trim() ?: return null
            return raw.toLongOrNull()?.takeIf { it >= 0L }
        }
    }
}
