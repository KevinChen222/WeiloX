package com.amplayer.navidrome.core.network.budget

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.INTERNAL_PLUGIN_SERVER_ID_HEADER
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer

/**
 * OkHttp application interceptor enforcing [PerSourceTrafficBudget] across `@PluginOkHttpClient`
 * calls (Media3 audio streaming, Coil cover art, and offline downloads).
 *
 * Reads [ServerId] from [Request.tag] (`ServerId::class.java`) or internal headers
 * ([INTERNAL_PLUGIN_SERVER_ID_HEADER] / [LEGACY_PLUGIN_SERVER_ID_HEADER]), strips any internal
 * header before forwarding, reads [SourceTrafficPriority] from [Request.tag] (defaulting to
 * [SourceTrafficPriority.INTERACTIVE]), and wraps [Response.body] in [PermitReleasingResponseBody]
 * so the permit stays held for the entire body stream and is guaranteed released on close/EOF/error.
 */
class PerSourceTrafficBudgetInterceptor(
    private val budget: PerSourceTrafficBudget,
    private val waitTimeoutMs: Long = PerSourceTrafficBudget.DEFAULT_BLOCKING_WAIT_TIMEOUT_MS,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val serverId = resolveServerId(original)
        val cleanedRequest = stripInternalBudgetHeaders(original, serverId)
        if (serverId == null) {
            return chain.proceed(cleanedRequest)
        }
        val priority = cleanedRequest.tag(SourceTrafficPriority::class.java)
            ?: SourceTrafficPriority.INTERACTIVE
        val permit = budget.acquireBlocking(
            serverId = serverId,
            priority = priority,
            waitTimeoutMs = waitTimeoutMs,
            isCanceled = chain.call()::isCanceled,
        )
        return try {
            val response = chain.proceed(cleanedRequest)
            try {
                response.newBuilder()
                    .body(PermitReleasingResponseBody(response.body, permit))
                    .build()
            } catch (t: Throwable) {
                response.close()
                permit.release()
                throw t
            }
        } catch (t: Throwable) {
            permit.release()
            throw t
        }
    }

    private fun resolveServerId(request: Request): ServerId? {
        request.tag(ServerId::class.java)?.let { return it }
        val rawHeader = request.headers(INTERNAL_PLUGIN_SERVER_ID_HEADER)
            .lastOrNull { it.isNotBlank() }
            ?: request.headers(LEGACY_PLUGIN_SERVER_ID_HEADER)
                .lastOrNull { it.isNotBlank() }
            ?: return null
        return runCatching { ServerId(rawHeader.trim()) }.getOrNull()
    }

    private fun stripInternalBudgetHeaders(request: Request, serverId: ServerId?): Request {
        val hasPrimaryHeader = request.headers(INTERNAL_PLUGIN_SERVER_ID_HEADER).isNotEmpty()
        val hasLegacyHeader = request.headers(LEGACY_PLUGIN_SERVER_ID_HEADER).isNotEmpty()
        val needsTag = serverId != null && request.tag(ServerId::class.java) == null
        if (!hasPrimaryHeader && !hasLegacyHeader && !needsTag) return request
        return request.newBuilder()
            .removeHeader(INTERNAL_PLUGIN_SERVER_ID_HEADER)
            .removeHeader(LEGACY_PLUGIN_SERVER_ID_HEADER)
            .apply {
                if (serverId != null) {
                    tag(ServerId::class.java, serverId)
                }
            }
            .build()
    }

    companion object {
        const val LEGACY_PLUGIN_SERVER_ID_HEADER: String = "X-WeiloX-Plugin-Server-Id"
    }
}

/**
 * Leak-safe [ResponseBody] wrapper that guarantees [TrafficPermit.release] runs exactly once
 * upon stream EOF, read [IOException], or [close] (even if callers close without reading).
 */
internal class PermitReleasingResponseBody(
    private val delegate: ResponseBody,
    private val permit: TrafficPermit,
) : ResponseBody() {
    private val wrappedSource: BufferedSource = object : ForwardingSource(delegate.source()) {
        override fun read(sink: Buffer, byteCount: Long): Long {
            return try {
                val read = super.read(sink, byteCount)
                if (read == -1L) {
                    permit.release()
                }
                read
            } catch (t: Throwable) {
                permit.release()
                throw t
            }
        }

        override fun close() {
            try {
                super.close()
            } finally {
                permit.release()
            }
        }
    }.buffer()

    override fun contentType(): MediaType? = delegate.contentType()

    override fun contentLength(): Long = delegate.contentLength()

    override fun source(): BufferedSource = wrappedSource

    override fun close() {
        try {
            super.close()
        } finally {
            permit.release()
        }
    }
}
