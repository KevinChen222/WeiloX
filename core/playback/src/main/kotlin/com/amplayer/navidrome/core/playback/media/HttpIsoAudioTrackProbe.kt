package com.amplayer.navidrome.core.playback.media

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.IsoAudioTracks
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** Reads ISO BMFF metadata from an authenticated, original-file download URL. */
internal class HttpIsoAudioTrackProbe(sharedClient: OkHttpClient) {
    private val client = sharedClient.newBuilder()
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .cache(null)
        .addNetworkInterceptor { chain ->
            // Reject before OkHttp can follow up on statuses such as 503 with Retry-After: 0.
            val response = chain.proceed(chain.request())
            if (response.code != 206) {
                chain.call().cancel()
                response.close()
                reject()
            }
            response
        }
        .build()

    suspend fun tracks(url: HttpUrl): List<AudioTrackInfo> = withContext(Dispatchers.IO) {
        try {
            withTimeoutOrNull(TIMEOUT_MS) {
                suspendCancellableCoroutine { continuation ->
                    // The parser is synchronous, so cancellation must close its current blocking call.
                    val reader = RangeReader(url, continuation.context)
                    continuation.invokeOnCancellation { reader.cancel() }
                    continuation.resumeWith(runSuspendCatching { reader.tracks() })
                }
            }.orEmpty()
        } catch (_: IOException) {
            ensureActive()
            emptyList()
        }
    }

    private inner class RangeReader(private val url: HttpUrl, private val context: CoroutineContext) {
        private val activeCall = AtomicReference<Call?>()
        private var assetLength: Long? = null
        private var strongEtag: String? = null
        private var requestsLeft = MAX_REQUESTS
        private var bytesLeft = MAX_BYTES

        fun cancel() {
            activeCall.get()?.cancel()
        }

        fun tracks(): List<AudioTrackInfo> {
            val firstHeader = ByteArray(8)
            read(0, ByteBuffer.wrap(firstHeader))
            return IsoAudioTracks.read(checkNotNull(assetLength)) { offset, target ->
                context.ensureActive()
                if (offset == 0L && target.remaining() == firstHeader.size) target.put(firstHeader)
                else read(offset, target)
            }.orEmpty()
        }

        private fun read(offset: Long, target: ByteBuffer) {
            val count = target.remaining()
            val knownLength = assetLength
            if (requestsLeft == 0 || count !in 1..bytesLeft || offset < 0 ||
                offset > (knownLength ?: Long.MAX_VALUE) - count
            ) reject()
            val end = offset + count - 1
            requestsLeft--
            bytesLeft -= count

            val request = Request.Builder().url(url)
                .header("Range", "bytes=$offset-$end")
                .header("Accept-Encoding", "identity")
                .apply { strongEtag?.let { header("If-Range", it) } }
                .build()
            val call = client.newCall(request)
            activeCall.set(call)
            try {
                context.ensureActive()
                call.execute().use { response ->
                    var accepted = false
                    try {
                        if (response.code != 206) reject()
                        val encodings = response.headers.values("Content-Encoding")
                        if (encodings.isNotEmpty() && !encodings.singleOrNull().equals("identity", ignoreCase = true)) {
                            reject()
                        }
                        val contentRange = response.headers.values("Content-Range").singleOrNull() ?: reject()
                        val (start, last, total) = CONTENT_RANGE.matchEntire(contentRange)?.destructured ?: reject()
                        val length = total.toLongOrNull() ?: reject()
                        if (start.toLongOrNull() != offset || last.toLongOrNull() != end || end >= length ||
                            (knownLength != null && length != knownLength)
                        ) reject()
                        val etag = response.header("ETag")
                        if (strongEtag != null && etag != null && etag != strongEtag) reject()

                        val body = response.body
                        val declaredLength = body.contentLength()
                        if (declaredLength != -1L && declaredLength != count.toLong()) reject()
                        val source = body.source()
                        while (target.hasRemaining()) {
                            context.ensureActive()
                            if (source.read(target) <= 0) reject()
                        }
                        if (!source.exhausted()) reject()
                        assetLength = length
                        // If-Range requires a strong entity tag.
                        if (knownLength == null) strongEtag = etag?.takeIf {
                            it.length >= 2 && it.first() == '"' && it.last() == '"'
                        }
                        accepted = true
                    } finally {
                        // Closing an unread body can drain bytes for connection reuse.
                        if (!accepted) call.cancel()
                    }
                }
            } finally {
                activeCall.set(null)
            }
        }
    }

    private companion object {
        const val MAX_REQUESTS = 32
        const val MAX_BYTES = 1024 * 1024
        const val TIMEOUT_MS = 8_000L
        val CONTENT_RANGE = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE)

        fun reject(): Nothing = throw IOException("Unusable ISO BMFF metadata range")
    }
}
