package com.amplayer.navidrome.core.lyrics.provider

import java.io.IOException
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Keep the Call cancellable until the bounded response body has been read and closed. */
internal suspend fun <T> OkHttpClient.readLyricsResponse(
    request: Request,
    read: (Response) -> T,
): T = suspendCancellableCoroutine { continuation ->
    val call = newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            continuation.resumeWith(runCatching {
                response.use { if (continuation.isActive) read(it) else throw IOException("Lyrics request cancelled") }
            })
        }
    })
}

internal fun Response.readLyricsText(maxBytes: Long): String {
    if (!isSuccessful) throw IOException("Lyrics request failed (HTTP $code)")
    if (body.contentLength() > maxBytes || body.source().request(maxBytes + 1)) {
        throw IOException("Lyrics response exceeds $maxBytes bytes")
    }
    return body.string()
}
