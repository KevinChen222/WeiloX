package com.amplayer.navidrome.core.playback.stream

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.DrmInitData
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.DummyExoMediaDrm
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.stream.drm.DrmNativeStageException
import com.amplayer.navidrome.core.playback.stream.drm.DrmOperationStage
import com.amplayer.navidrome.core.playback.stream.drm.DrmSessionDiagnosticTracker
import com.amplayer.navidrome.core.playback.stream.drm.DrmSessionSecurityLevel
import com.amplayer.navidrome.core.playback.stream.drm.MediaDrmErrorExtractor
import com.amplayer.navidrome.core.playback.stream.drm.ObservingExoMediaDrm
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDrmConfig
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.subsonic.PluginOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.PluginOutboundBlockedException
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal enum class DrmRequestPhase {
    PROVISIONING,
    LICENSE,
}

internal enum class DrmNetworkStage {
    DNS,
    CONNECT,
    TLS,
    HTTP,
    PLUGIN_HOOK,
    UNKNOWN,
}

/**
 * Redacted DRM callback failure carrying phase, network stage, attempt count, elapsed duration,
 * and optional HTTP status without exposing URLs, query parameters, headers, challenges,
 * license responses, contexts, device identifiers, or account data.
 */
internal class DrmCallbackStageException(
    val phase: DrmRequestPhase,
    val networkStage: DrmNetworkStage,
    val attempt: Int,
    val elapsedMs: Long,
    val httpStatusCode: Int? = null,
    val isCanceled: Boolean = false,
    val rootCauseName: String,
    cause: Throwable? = null,
) : IOException(
    "phase=${phase.name} stage=${networkStage.name} attempt=$attempt elapsedMs=$elapsedMs " +
        "httpStatus=${httpStatusCode ?: "none"} canceled=$isCanceled error=$rootCauseName",
    cause,
)

internal data class DrmHttpTimeouts(
    val connectTimeoutMs: Long,
    val readTimeoutMs: Long,
    val writeTimeoutMs: Long,
    val callTimeoutMs: Long,
    val retryOnConnectionFailure: Boolean = true,
)

/**
 * Per-key-session metadata captured from [ExoMediaDrm.getKeyRequest] before Media3 invokes
 * [MediaDrmCallback.executeKeyRequest], allowing key requests to carry PSSH/KID metadata
 * without coupling to any platform-specific contract.
 */
internal data class DrmKeySessionMetadata(
    val initDataBase64: String? = null,
    val keyIds: List<String> = emptyList(),
    val keyServerUrl: String? = null,
)

internal class DrmKeySessionMetadataStore(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, DrmKeySessionMetadata>(16, 0.75f, true)

    fun record(challenge: ByteArray, metadata: DrmKeySessionMetadata) {
        if (challenge.isEmpty()) return
        val key = sha256Hex(challenge)
        synchronized(lock) {
            entries[key] = metadata
            while (entries.size > maxEntries) {
                entries.remove(entries.keys.first())
            }
        }
    }

    fun peek(challenge: ByteArray): DrmKeySessionMetadata? {
        if (challenge.isEmpty()) return null
        val key = sha256Hex(challenge)
        return synchronized(lock) { entries[key] }
    }

    fun consume(challenge: ByteArray): DrmKeySessionMetadata? {
        if (challenge.isEmpty()) return null
        val key = sha256Hex(challenge)
        return synchronized(lock) { entries.remove(key) }
    }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    companion object {
        private const val DEFAULT_MAX_ENTRIES: Int = 32

        internal fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val hex = StringBuilder(digest.size * 2)
            for (b in digest) {
                hex.append(HEX_CHARS[(b.toInt() ushr 4) and 0x0F])
                hex.append(HEX_CHARS[b.toInt() and 0x0F])
            }
            return hex.toString()
        }

        /**
         * Extracts unique 16-byte key IDs in encounter order from ISO BMFF `pssh` boxes
         * (version 1 explicit KID table and Widevine PSSH protobuf field 2 key_id entries).
         *
         * When [requireWidevineSystemIdForProtobuf] is true, Widevine protobuf parsing inside
         * `pssh` boxes only runs when the box `systemId` equals [C.WIDEVINE_UUID], preventing
         * false matches on non-Widevine payloads while still reading v1 explicit KIDs from any
         * parsed `pssh` box.
         */
        internal fun extractKeyIdBytesFromPssh(
            initData: ByteArray,
            allowRawWidevineProtobuf: Boolean = true,
            requireWidevineSystemIdForProtobuf: Boolean = false,
        ): List<ByteArray> {
            if (initData.isEmpty()) return emptyList()
            val found = LinkedHashMap<String, ByteArray>()
            val buf = ByteBuffer.wrap(initData)
            var parsedPsshBox = false
            while (buf.remaining() >= 8) {
                val boxStart = buf.position()
                val rawSize = buf.int.toLong() and 0xFFFFFFFFL
                val type = buf.int
                val boxSize = when {
                    rawSize == 0L -> (initData.size - boxStart).toLong()
                    rawSize == 1L && buf.remaining() >= 8 -> buf.long
                    rawSize >= 8L -> rawSize
                    else -> break
                }
                val boxEnd = (boxStart + boxSize).coerceAtMost(initData.size.toLong()).toInt()
                if (boxEnd <= boxStart) break
                if (type == PSSH_BOX_TYPE && buf.position() + 20 <= boxEnd) {
                    parsedPsshBox = true
                    val versionAndFlags = buf.int
                    val version = (versionAndFlags ushr 24) and 0xFF
                    val systemId = UUID(buf.long, buf.long)
                    if (version >= 1 && buf.position() + 4 <= boxEnd) {
                        val kidCount = buf.int
                        if (kidCount in 1..64) {
                            repeat(kidCount) {
                                if (buf.position() + 16 <= boxEnd) {
                                    val kid = ByteArray(16)
                                    buf.get(kid)
                                    found.putIfAbsent(toHex(kid), kid)
                                }
                            }
                        }
                    }
                    if (buf.position() + 4 <= boxEnd) {
                        val dataSize = buf.int
                        if (dataSize > 0 && buf.position() + dataSize <= boxEnd) {
                            val shouldParseWidevineProto =
                                !requireWidevineSystemIdForProtobuf || systemId == C.WIDEVINE_UUID
                            if (shouldParseWidevineProto) {
                                val dataBytes = ByteArray(dataSize)
                                buf.get(dataBytes)
                                parseWidevineProtobufKeyIdBytes(dataBytes, found)
                            }
                        }
                    }
                }
                buf.position(boxEnd)
            }
            if (!parsedPsshBox && allowRawWidevineProtobuf) {
                parseWidevineProtobufKeyIdBytes(initData, found)
            }
            return found.values.toList()
        }

        /**
         * Extracts lowercase 32-hex key IDs from ISO BMFF `pssh` boxes (version 1 explicit KID
         * table and Widevine PSSH protobuf field 2 key_id entries).
         */
        internal fun extractKeyIdsFromPssh(initData: ByteArray): List<String> =
            extractKeyIdBytesFromPssh(
                initData = initData,
                allowRawWidevineProtobuf = true,
                requireWidevineSystemIdForProtobuf = false,
            ).map(::toHex)

        private fun parseWidevineProtobufKeyIdBytes(
            payload: ByteArray,
            out: MutableMap<String, ByteArray>,
        ) {
            var pos = 0
            while (pos < payload.size) {
                val tagInfo = readVarint(payload, pos) ?: return
                val tag = tagInfo.first
                pos = tagInfo.second
                val fieldNumber = (tag ushr 3).toInt()
                val wireType = (tag and 0x7L).toInt()
                when (wireType) {
                    0 -> {
                        val skipped = readVarint(payload, pos) ?: return
                        pos = skipped.second
                    }
                    1 -> {
                        if (pos + 8 > payload.size) return
                        pos += 8
                    }
                    2 -> {
                        val lenInfo = readVarint(payload, pos) ?: return
                        val len = lenInfo.first.toInt()
                        pos = lenInfo.second
                        if (len < 0 || pos + len > payload.size) return
                        if (fieldNumber == 2 && len == 16) {
                            val kid = payload.copyOfRange(pos, pos + len)
                            out.putIfAbsent(toHex(kid), kid)
                        }
                        pos += len
                    }
                    5 -> {
                        if (pos + 4 > payload.size) return
                        pos += 4
                    }
                    else -> return
                }
            }
        }

        private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int>? {
            var result = 0L
            var shift = 0
            var idx = start
            while (idx < bytes.size && shift < 64) {
                val b = bytes[idx].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                idx++
                if ((b and 0x80) == 0) return result to idx
                shift += 7
            }
            return null
        }

        private fun toHex(bytes: ByteArray): String {
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(HEX_CHARS[(b.toInt() ushr 4) and 0x0F])
                sb.append(HEX_CHARS[b.toInt() and 0x0F])
            }
            return sb.toString()
        }

        private const val PSSH_BOX_TYPE: Int = 0x70737368 // "pssh"
        private val HEX_CHARS = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
        )
    }
}

/**
 * Bounded Media3 [LoadErrorHandlingPolicy] for DRM provisioning and license requests.
 *
 * Allows at most one short-backoff retry on transient network/timeout/5xx errors so total
 * provisioning wait stays bounded (~20-25s) independently of audio segment read timeouts, while
 * failing fast on canceled requests, TLS certificate errors, outbound blocks, plugin rejections,
 * and non-retryable HTTP 4xx responses.
 */
@UnstableApi
internal class PluginDrmLoadErrorHandlingPolicy(
    private val maxRetryCount: Int = DEFAULT_MAX_RETRY_COUNT,
    private val retryBackoffMs: Long = DEFAULT_RETRY_BACKOFF_MS,
) : LoadErrorHandlingPolicy {

    override fun getFallbackSelectionFor(
        fallbackOptions: LoadErrorHandlingPolicy.FallbackOptions,
        loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo,
    ): LoadErrorHandlingPolicy.FallbackSelection? = null

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        computeRetryDelayMs(
            exception = loadErrorInfo.exception,
            errorCount = loadErrorInfo.errorCount,
            maxRetryCount = maxRetryCount,
            retryBackoffMs = retryBackoffMs,
        )

    override fun getMinimumLoadableRetryCount(dataType: Int): Int =
        maxRetryCount.coerceAtLeast(0)

    companion object {
        const val DEFAULT_MAX_RETRY_COUNT: Int = 1
        const val DEFAULT_RETRY_BACKOFF_MS: Long = 1_000L

        private val RETRYABLE_HTTP_CODES: Set<Int> = setOf(408, 429, 500, 502, 503, 504)

        internal fun computeRetryDelayMs(
            exception: Throwable,
            errorCount: Int,
            maxRetryCount: Int = DEFAULT_MAX_RETRY_COUNT,
            retryBackoffMs: Long = DEFAULT_RETRY_BACKOFF_MS,
        ): Long {
            if (errorCount < 1 || errorCount > maxRetryCount.coerceAtLeast(0)) {
                return C.TIME_UNSET
            }
            return if (isRetryableDrmException(exception)) {
                retryBackoffMs.coerceAtLeast(0L)
            } else {
                C.TIME_UNSET
            }
        }

        internal fun isRetryableDrmException(exception: Throwable): Boolean {
            val chain = MediaDrmErrorExtractor.walkCauseChain(exception)

            if (chain.any { it is DrmNativeStageException || MediaDrmErrorExtractor.isMediaDrmStateThrowable(it) }) {
                return false
            }
            if (chain.any { it is DrmCallbackStageException && it.isCanceled }) return false
            if (chain.any { it is CancellationException }) return false
            if (chain.any {
                    it is PluginOutboundBlockedException ||
                        it is PluginLocalHelperUnavailableException ||
                        it is PluginSourceException
                }
            ) {
                return false
            }

            if (chain.any {
                    it is CertificateException ||
                        it is CertPathValidatorException ||
                        it is SSLPeerUnverifiedException
                }
            ) {
                return false
            }

            val hasTransientTimeoutOrEof = chain.any {
                it is SocketTimeoutException ||
                    it is InterruptedIOException ||
                    it is EOFException
            }
            if (chain.any { it is SSLHandshakeException } && !hasTransientTimeoutOrEof) {
                return false
            }

            val stageEx = chain.firstOrNull { it is DrmCallbackStageException } as? DrmCallbackStageException
            if (stageEx?.httpStatusCode != null) {
                return stageEx.httpStatusCode in RETRYABLE_HTTP_CODES || stageEx.httpStatusCode in 500..599
            }

            return chain.any {
                it is SocketTimeoutException ||
                    it is InterruptedIOException ||
                    it is ConnectException ||
                    it is UnknownHostException ||
                    it is NoRouteToHostException ||
                    it is SocketException ||
                    it is EOFException
            }
        }
    }
}

/**
 * Clean-room Media3 [MediaDrmCallback] supporting standard Android `MediaDrm` (Widevine & ClearKey)
 * over `@PluginOkHttpClient` (with [PluginOutboundUrlGuard] enforcement on license URLs) as well as
 * optional sandboxed `acquireDrmLicense(request)` delegation via [PluginDrmLicenseResolver].
 *
 * Security & privacy:
 * - Never logs URLs, query parameters, DRM challenges, license payloads, server certificates,
 *   request/response headers, context JSON, device identifiers, or account data.
 * - Device provisioning (`executeProvisionRequest`) uses only the system-provided `defaultUrl`
 *   over a dedicated bounded OkHttp client derived from `@PluginOkHttpClient` (preserving security
 *   interceptors, system DNS/proxy, and TLS validation) and NEVER delegates to plugin hooks.
 * - Direct license requests attach `X-WeiloX-Internal-Server-Id` so `@PluginOkHttpClient` enforces
 *   per-plugin `networkPolicy.allowedHosts` and SSRF checks.
 */
@UnstableApi
internal class PluginMediaDrmCallback(
    private val serverId: ServerId,
    private val drmConfig: PluginDrmConfig,
    private val pluginOkHttpClient: OkHttpClient,
    private val drmLicenseResolver: PluginDrmLicenseResolver? = null,
    private val licenseTimeoutMs: Long = DEFAULT_LICENSE_TIMEOUT_MS,
    private val provisionTimeouts: DrmHttpTimeouts = DEFAULT_PROVISION_TIMEOUTS,
    private val licenseHttpTimeouts: DrmHttpTimeouts = DrmHttpTimeouts(
        connectTimeoutMs = DEFAULT_LICENSE_CONNECT_TIMEOUT_MS,
        readTimeoutMs = DEFAULT_LICENSE_READ_TIMEOUT_MS,
        writeTimeoutMs = DEFAULT_LICENSE_WRITE_TIMEOUT_MS,
        callTimeoutMs = licenseTimeoutMs,
        retryOnConnectionFailure = true,
    ),
    private val uriParser: (String) -> Uri = Uri::parse,
    private val diagnosticsLogger: (String) -> Unit = { line -> Log.i(LOG_TAG, line) },
    private val elapsedMsProvider: () -> Long = { System.nanoTime() / 1_000_000L },
    private val metadataStore: DrmKeySessionMetadataStore? = null,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    private val diagnosticTracker: DrmSessionDiagnosticTracker? = null,
) : MediaDrmCallback {

    private val canceled = AtomicBoolean(false)
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    private val activeJobs = ConcurrentHashMap.newKeySet<Job>()
    private val provisionAttempts = AtomicInteger(0)
    private val licenseAttempts = AtomicInteger(0)

    /**
     * Cancels and abandons all in-flight provisioning and license requests immediately (e.g. on
     * track switch, release, stop, or account change) so stalled sockets cannot block shutdown or
     * pollute a newly selected item.
     */
    fun cancel() {
        if (!canceled.compareAndSet(false, true)) return
        activeCalls.forEach { call -> runCatching { call.cancel() } }
        activeCalls.clear()
        activeJobs.forEach { job -> runCatching { job.cancel() } }
        activeJobs.clear()
    }

    val isCanceled: Boolean
        get() = canceled.get()

    override fun executeProvisionRequest(
        uuid: UUID,
        request: ExoMediaDrm.ProvisionRequest,
    ): MediaDrmCallback.Response {
        val defaultUrl = request.defaultUrl.trim()
        if (defaultUrl == DrmSessionDiagnosticTracker.LOCAL_PROVISION_FAILURE_SENTINEL) {
            val nativeFailure = diagnosticTracker?.consumePendingProvisionFailure()
                ?: DrmNativeStageException(
                    correlationId = diagnosticTracker?.correlationId ?: DrmSessionDiagnosticTracker.newCorrelationId(),
                    stage = DrmOperationStage.GET_PROVISION_REQUEST,
                    scheme = drmConfig.scheme,
                    sessionSecurityLevel = diagnosticTracker?.currentSecurityLevel()
                        ?: DrmSessionSecurityLevel.SessionNotOpened,
                    stageSequence = diagnosticTracker?.stageSequenceSnapshot().orEmpty(),
                    rootCauseName = "MediaDrmStateException",
                )
            throw createCallbackException(
                uriString = REDACTED_PROVISION_URI,
                cause = nativeFailure,
            )
        }
        val attempt = provisionAttempts.incrementAndGet()
        val startMs = elapsedMsProvider()
        if (canceled.get()) {
            throw buildCanceledException(DrmRequestPhase.PROVISIONING, attempt, 0L)
        }
        val httpRequest = try {
            val separator = if ('?' in defaultUrl) "&" else "?"
            val signedPayload = String(request.data, Charsets.UTF_8)
            val provisionUrl = "$defaultUrl${separator}signedRequest=$signedPayload"
            Request.Builder()
                .url(provisionUrl)
                .post(ByteArray(0).toRequestBody(OCTET_STREAM_MEDIA_TYPE))
                .build()
        } catch (t: Throwable) {
            val elapsedMs = (elapsedMsProvider() - startMs).coerceAtLeast(0L)
            logDiagnostic(
                phase = DrmRequestPhase.PROVISIONING,
                stage = DrmNetworkStage.UNKNOWN,
                attempt = attempt,
                elapsedMs = elapsedMs,
                httpStatus = null,
                isCanceled = false,
                errorName = t.javaClass.simpleName,
            )
            throw createCallbackException(
                uriString = REDACTED_PROVISION_URI,
                cause = DrmCallbackStageException(
                    phase = DrmRequestPhase.PROVISIONING,
                    networkStage = DrmNetworkStage.UNKNOWN,
                    attempt = attempt,
                    elapsedMs = elapsedMs,
                    rootCauseName = t.javaClass.simpleName,
                    cause = IllegalArgumentException("Invalid DRM provisioning URL"),
                ),
            )
        }
        return MediaDrmCallback.Response(
            executeHttpPost(
                httpRequest = httpRequest,
                phase = DrmRequestPhase.PROVISIONING,
                timeouts = provisionTimeouts,
                attempt = attempt,
                startMs = startMs,
            ),
        )
    }

    override fun executeKeyRequest(
        uuid: UUID,
        request: ExoMediaDrm.KeyRequest,
    ): MediaDrmCallback.Response {
        val attempt = licenseAttempts.incrementAndGet()
        val startMs = elapsedMsProvider()
        if (canceled.get()) {
            throw buildCanceledException(DrmRequestPhase.LICENSE, attempt, 0L)
        }
        val capturedMetadata = metadataStore?.peek(request.data)
        if (drmConfig.usePluginLicenseHook) {
            val responseBytes = executePluginHookKeyRequest(
                uuid = uuid,
                request = request,
                capturedMetadata = capturedMetadata,
                attempt = attempt,
                startMs = startMs,
            )
            metadataStore?.consume(request.data)
            return MediaDrmCallback.Response(responseBytes)
        }
        val targetUrl = drmConfig.licenseUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: request.licenseServerUrl.trim().takeIf { it.isNotEmpty() }
            ?: capturedMetadata?.keyServerUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: run {
                val elapsedMs = (elapsedMsProvider() - startMs).coerceAtLeast(0L)
                logDiagnostic(
                    phase = DrmRequestPhase.LICENSE,
                    stage = DrmNetworkStage.UNKNOWN,
                    attempt = attempt,
                    elapsedMs = elapsedMs,
                    httpStatus = null,
                    isCanceled = false,
                    errorName = "IllegalStateException",
                )
                throw createCallbackException(
                    uriString = REDACTED_LICENSE_URI,
                    cause = DrmCallbackStageException(
                        phase = DrmRequestPhase.LICENSE,
                        networkStage = DrmNetworkStage.UNKNOWN,
                        attempt = attempt,
                        elapsedMs = elapsedMs,
                        rootCauseName = "IllegalStateException",
                        cause = IllegalStateException("DRM license URL is missing"),
                    ),
                )
            }

        val httpRequest = try {
            val defaultContentType = if (uuid == C.CLEARKEY_UUID) {
                JSON_MEDIA_TYPE
            } else {
                OCTET_STREAM_MEDIA_TYPE
            }
            val guardedHeaders = PluginOutboundUrlGuard.attachInternalServerIdHeader(
                headers = drmConfig.licenseHeaders,
                serverId = serverId,
            )
            val hasExplicitContentType = guardedHeaders.keys.any { it.equals("Content-Type", ignoreCase = true) }
            val builder = Request.Builder()
                .url(targetUrl)
                .post(request.data.toRequestBody(if (hasExplicitContentType) null else defaultContentType))
            for ((name, value) in guardedHeaders) {
                if (name.isNotBlank()) {
                    builder.header(name, value)
                }
            }
            builder.build()
        } catch (t: Throwable) {
            val elapsedMs = (elapsedMsProvider() - startMs).coerceAtLeast(0L)
            logDiagnostic(
                phase = DrmRequestPhase.LICENSE,
                stage = DrmNetworkStage.UNKNOWN,
                attempt = attempt,
                elapsedMs = elapsedMs,
                httpStatus = null,
                isCanceled = false,
                errorName = t.javaClass.simpleName,
            )
            throw createCallbackException(
                uriString = REDACTED_LICENSE_URI,
                cause = DrmCallbackStageException(
                    phase = DrmRequestPhase.LICENSE,
                    networkStage = DrmNetworkStage.UNKNOWN,
                    attempt = attempt,
                    elapsedMs = elapsedMs,
                    rootCauseName = t.javaClass.simpleName,
                    cause = IllegalArgumentException("Invalid DRM license URL"),
                ),
            )
        }
        val responseBytes = executeHttpPost(
            httpRequest = httpRequest,
            phase = DrmRequestPhase.LICENSE,
            timeouts = licenseHttpTimeouts,
            attempt = attempt,
            startMs = startMs,
        )
        metadataStore?.consume(request.data)
        return MediaDrmCallback.Response(responseBytes)
    }

    private fun executePluginHookKeyRequest(
        uuid: UUID,
        request: ExoMediaDrm.KeyRequest,
        capturedMetadata: DrmKeySessionMetadata?,
        attempt: Int,
        startMs: Long,
    ): ByteArray {
        val resolver = drmLicenseResolver?.takeIf { it.supports(serverId) }
            ?: run {
                val elapsedMs = (elapsedMsProvider() - startMs).coerceAtLeast(0L)
                logDiagnostic(
                    phase = DrmRequestPhase.LICENSE,
                    stage = DrmNetworkStage.PLUGIN_HOOK,
                    attempt = attempt,
                    elapsedMs = elapsedMs,
                    httpStatus = null,
                    isCanceled = false,
                    errorName = "IllegalStateException",
                )
                throw createCallbackException(
                    uriString = REDACTED_LICENSE_URI,
                    cause = DrmCallbackStageException(
                        phase = DrmRequestPhase.LICENSE,
                        networkStage = DrmNetworkStage.PLUGIN_HOOK,
                        attempt = attempt,
                        elapsedMs = elapsedMs,
                        rootCauseName = "IllegalStateException",
                        cause = IllegalStateException("Plugin DRM license resolver is unavailable"),
                    ),
                )
            }
        val scheme = when (uuid) {
            C.CLEARKEY_UUID -> PluginDrmScheme.CLEARKEY
            else -> drmConfig.scheme
        }
        val rawKeyServerUrl = request.licenseServerUrl.trim().takeIf { it.isNotEmpty() }
            ?: capturedMetadata?.keyServerUrl?.trim()?.takeIf { it.isNotEmpty() }
        val streamLicenseUrl = drmConfig.licenseUrl?.trim()?.takeIf { it.isNotEmpty() }
        val licenseRequest = PluginDrmLicenseRequest(
            scheme = scheme,
            keyRequestBase64 = Base64.getEncoder().encodeToString(request.data),
            defaultUrl = rawKeyServerUrl ?: streamLicenseUrl,
            requestType = mapKeyRequestType(request.requestType),
            contextJson = drmConfig.keyRequestContextJson,
            licenseUrl = streamLicenseUrl,
            keyServerUrl = rawKeyServerUrl,
            initDataBase64 = capturedMetadata?.initDataBase64,
            keyIds = capturedMetadata?.keyIds.orEmpty(),
        )
        val result = try {
            runBlocking {
                executeCancellablePluginHook(resolver, licenseRequest)
            }
        } catch (t: Throwable) {
            val elapsedMs = (elapsedMsProvider() - startMs).coerceAtLeast(0L)
            val wasCanceled = canceled.get() || (t is CancellationException && t !is kotlinx.coroutines.TimeoutCancellationException)
            logDiagnostic(
                phase = DrmRequestPhase.LICENSE,
                stage = DrmNetworkStage.PLUGIN_HOOK,
                attempt = attempt,
                elapsedMs = elapsedMs,
                httpStatus = null,
                isCanceled = wasCanceled,
                errorName = t.javaClass.simpleName,
            )
            throw createCallbackException(
                uriString = REDACTED_LICENSE_URI,
                cause = DrmCallbackStageException(
                    phase = DrmRequestPhase.LICENSE,
                    networkStage = DrmNetworkStage.PLUGIN_HOOK,
                    attempt = attempt,
                    elapsedMs = elapsedMs,
                    isCanceled = wasCanceled,
                    rootCauseName = t.javaClass.simpleName,
                    cause = t,
                ),
            )
        }
        val elapsedMs = (elapsedMsProvider() - startMs).coerceAtLeast(0L)
        return result.getOrElse { error ->
            val wasCanceled = canceled.get()
            logDiagnostic(
                phase = DrmRequestPhase.LICENSE,
                stage = DrmNetworkStage.PLUGIN_HOOK,
                attempt = attempt,
                elapsedMs = elapsedMs,
                httpStatus = null,
                isCanceled = wasCanceled,
                errorName = error.javaClass.simpleName,
            )
            throw createCallbackException(
                uriString = REDACTED_LICENSE_URI,
                cause = DrmCallbackStageException(
                    phase = DrmRequestPhase.LICENSE,
                    networkStage = DrmNetworkStage.PLUGIN_HOOK,
                    attempt = attempt,
                    elapsedMs = elapsedMs,
                    isCanceled = wasCanceled,
                    rootCauseName = error.javaClass.simpleName,
                    cause = error,
                ),
            )
        }.also {
            logDiagnostic(
                phase = DrmRequestPhase.LICENSE,
                stage = DrmNetworkStage.PLUGIN_HOOK,
                attempt = attempt,
                elapsedMs = elapsedMs,
                httpStatus = null,
                isCanceled = false,
                errorName = null,
            )
        }
    }

    private suspend fun CoroutineScope.executeCancellablePluginHook(
        resolver: PluginDrmLicenseResolver,
        licenseRequest: PluginDrmLicenseRequest,
    ): Result<ByteArray> {
        val deferred = async {
            withTimeout(licenseTimeoutMs) {
                resolver.acquireDrmLicense(serverId, licenseRequest)
            }
        }
        activeJobs.add(deferred)
        if (canceled.get()) {
            deferred.cancel()
        }
        return try {
            deferred.await()
        } finally {
            activeJobs.remove(deferred)
        }
    }

    private fun executeHttpPost(
        httpRequest: Request,
        phase: DrmRequestPhase,
        timeouts: DrmHttpTimeouts,
        attempt: Int,
        startMs: Long,
    ): ByteArray {
        val stageTracker = StageTrackingEventListener()
        val boundedClient = PluginOkHttpClientFactory.createDrmClient(
            baseClient = pluginOkHttpClient,
            connectTimeoutMs = timeouts.connectTimeoutMs,
            readTimeoutMs = timeouts.readTimeoutMs,
            writeTimeoutMs = timeouts.writeTimeoutMs,
            callTimeoutMs = timeouts.callTimeoutMs,
            retryOnConnectionFailure = timeouts.retryOnConnectionFailure,
            eventListenerFactory = EventListener.Factory { stageTracker },
        )

        val call = boundedClient.newCall(httpRequest)
        activeCalls.add(call)
        if (canceled.get()) {
            call.cancel()
            activeCalls.remove(call)
            val elapsedMs = (elapsedMsProvider() - startMs).coerceAtLeast(0L)
            throw buildCanceledException(phase, attempt, elapsedMs)
        }

        val redactedUri = if (phase == DrmRequestPhase.PROVISIONING) REDACTED_PROVISION_URI else REDACTED_LICENSE_URI
        return try {
            call.execute().use { response ->
                val bytes = response.body.bytes()
                val elapsedMs = (elapsedMsProvider() - startMs).coerceAtLeast(0L)
                if (!response.isSuccessful) {
                    val stage = stageTracker.currentStage().let {
                        if (it == DrmNetworkStage.UNKNOWN) DrmNetworkStage.HTTP else it
                    }
                    logDiagnostic(
                        phase = phase,
                        stage = stage,
                        attempt = attempt,
                        elapsedMs = elapsedMs,
                        httpStatus = response.code,
                        isCanceled = false,
                        errorName = "HttpStatusException",
                    )
                    throw createCallbackException(
                        uriString = redactedUri,
                        cause = DrmCallbackStageException(
                            phase = phase,
                            networkStage = stage,
                            attempt = attempt,
                            elapsedMs = elapsedMs,
                            httpStatusCode = response.code,
                            rootCauseName = "HttpStatusException",
                        ),
                    )
                }
                logDiagnostic(
                    phase = phase,
                    stage = stageTracker.currentStage().let {
                        if (it == DrmNetworkStage.UNKNOWN) DrmNetworkStage.HTTP else it
                    },
                    attempt = attempt,
                    elapsedMs = elapsedMs,
                    httpStatus = response.code,
                    isCanceled = false,
                    errorName = null,
                )
                bytes
            }
        } catch (e: MediaDrmCallbackException) {
            throw e
        } catch (t: Throwable) {
            val elapsedMs = (elapsedMsProvider() - startMs).coerceAtLeast(0L)
            val wasCanceled = canceled.get()
            val stage = stageTracker.currentStage()
            logDiagnostic(
                phase = phase,
                stage = stage,
                attempt = attempt,
                elapsedMs = elapsedMs,
                httpStatus = null,
                isCanceled = wasCanceled,
                errorName = t.javaClass.simpleName,
            )
            throw createCallbackException(
                uriString = redactedUri,
                cause = DrmCallbackStageException(
                    phase = phase,
                    networkStage = stage,
                    attempt = attempt,
                    elapsedMs = elapsedMs,
                    isCanceled = wasCanceled,
                    rootCauseName = t.javaClass.simpleName,
                    cause = t,
                ),
            )
        } finally {
            activeCalls.remove(call)
        }
    }

    private fun buildCanceledException(
        phase: DrmRequestPhase,
        attempt: Int,
        elapsedMs: Long,
    ): MediaDrmCallbackException {
        logDiagnostic(
            phase = phase,
            stage = DrmNetworkStage.UNKNOWN,
            attempt = attempt,
            elapsedMs = elapsedMs,
            httpStatus = null,
            isCanceled = true,
            errorName = "CancellationException",
        )
        val redactedUri = if (phase == DrmRequestPhase.PROVISIONING) REDACTED_PROVISION_URI else REDACTED_LICENSE_URI
        return createCallbackException(
            uriString = redactedUri,
            cause = DrmCallbackStageException(
                phase = phase,
                networkStage = DrmNetworkStage.UNKNOWN,
                attempt = attempt,
                elapsedMs = elapsedMs,
                isCanceled = true,
                rootCauseName = "CancellationException",
            ),
        )
    }

    private fun logDiagnostic(
        phase: DrmRequestPhase,
        stage: DrmNetworkStage,
        attempt: Int,
        elapsedMs: Long,
        httpStatus: Int?,
        isCanceled: Boolean,
        errorName: String?,
    ) {
        val retries = (attempt - 1).coerceAtLeast(0)
        val line = if (errorName == null) {
            "phase=${phase.name} stage=${stage.name} attempt=$attempt retries=$retries " +
                "elapsedMs=$elapsedMs httpStatus=${httpStatus ?: "none"} result=ok"
        } else {
            "phase=${phase.name} stage=${stage.name} attempt=$attempt retries=$retries " +
                "elapsedMs=$elapsedMs httpStatus=${httpStatus ?: "none"} canceled=$isCanceled " +
                "result=error error=$errorName"
        }
        val opStage = if (phase == DrmRequestPhase.PROVISIONING) {
            DrmOperationStage.PROVISION_HTTP
        } else {
            DrmOperationStage.LICENSE_HTTP
        }
        val outcomeToken = if (errorName == null) {
            "ok:${httpStatus ?: "none"}"
        } else {
            "FAILED:$errorName:${httpStatus ?: stage.name}"
        }
        diagnosticTracker?.recordStageEvent(
            stage = opStage,
            outcome = outcomeToken,
            level = if (errorName == null) PluginLogLevel.INFO else PluginLogLevel.ERROR,
            detail = "attempt=$attempt elapsedMs=$elapsedMs stage=${stage.name}",
        )
        runCatching { diagnosticsLogger(line) }
        diagnosticLogger.log(
            level = if (errorName == null) PluginLogLevel.INFO else PluginLogLevel.ERROR,
            category = PluginLogCategory.DRM,
            pluginId = serverId.pluginIdOrNull,
            event = "drm_${phase.name.lowercase()}",
            message = line,
            detail = "scheme=${drmConfig.scheme.wireKey} hook=${drmConfig.usePluginLicenseHook}",
        )
    }

    private fun createCallbackException(
        uriString: String,
        cause: Throwable,
    ): MediaDrmCallbackException {
        val uri = safeUri(uriString)
        return MediaDrmCallbackException(
            DataSpec(uri),
            uri,
            emptyMap(),
            0L,
            cause,
        )
    }

    private fun safeUri(raw: String): Uri =
        runCatching { uriParser(raw) }.getOrNull() ?: Uri.EMPTY

    private class StageTrackingEventListener : EventListener() {
        private val stage = AtomicReference(DrmNetworkStage.UNKNOWN)

        fun currentStage(): DrmNetworkStage = stage.get()

        override fun dnsStart(call: Call, domainName: String) {
            stage.set(DrmNetworkStage.DNS)
        }

        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
            stage.compareAndSet(DrmNetworkStage.UNKNOWN, DrmNetworkStage.DNS)
        }

        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            stage.set(DrmNetworkStage.CONNECT)
        }

        override fun secureConnectStart(call: Call) {
            stage.set(DrmNetworkStage.TLS)
        }

        override fun secureConnectEnd(call: Call, handshake: Handshake?) {
            stage.set(DrmNetworkStage.HTTP)
        }

        override fun connectEnd(
            call: Call,
            inetSocketAddress: InetSocketAddress,
            proxy: Proxy,
            protocol: Protocol?,
        ) {
            stage.set(DrmNetworkStage.HTTP)
        }

        override fun requestHeadersStart(call: Call) {
            stage.set(DrmNetworkStage.HTTP)
        }

        override fun responseHeadersStart(call: Call) {
            stage.set(DrmNetworkStage.HTTP)
        }

        override fun responseBodyStart(call: Call) {
            stage.set(DrmNetworkStage.HTTP)
        }
    }

    companion object {
        private const val LOG_TAG: String = "PlaybackDrm"
        private const val REDACTED_PROVISION_URI: String = "drm://provisioning"
        private const val REDACTED_LICENSE_URI: String = "drm://license"

        const val DEFAULT_PROVISION_CONNECT_TIMEOUT_MS: Long = 6_000L
        const val DEFAULT_PROVISION_READ_TIMEOUT_MS: Long = 8_000L
        const val DEFAULT_PROVISION_WRITE_TIMEOUT_MS: Long = 8_000L
        const val DEFAULT_PROVISION_CALL_TIMEOUT_MS: Long = 10_000L

        const val DEFAULT_LICENSE_CONNECT_TIMEOUT_MS: Long = 10_000L
        const val DEFAULT_LICENSE_READ_TIMEOUT_MS: Long = 15_000L
        const val DEFAULT_LICENSE_WRITE_TIMEOUT_MS: Long = 15_000L
        const val DEFAULT_LICENSE_TIMEOUT_MS: Long = 20_000L

        val DEFAULT_PROVISION_TIMEOUTS: DrmHttpTimeouts = DrmHttpTimeouts(
            connectTimeoutMs = DEFAULT_PROVISION_CONNECT_TIMEOUT_MS,
            readTimeoutMs = DEFAULT_PROVISION_READ_TIMEOUT_MS,
            writeTimeoutMs = DEFAULT_PROVISION_WRITE_TIMEOUT_MS,
            callTimeoutMs = DEFAULT_PROVISION_CALL_TIMEOUT_MS,
            retryOnConnectionFailure = true,
        )

        private val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()

        internal fun mapKeyRequestType(requestType: Int): String = when (requestType) {
            ExoMediaDrm.KeyRequest.REQUEST_TYPE_INITIAL -> "initial"
            ExoMediaDrm.KeyRequest.REQUEST_TYPE_RENEWAL -> "renewal"
            ExoMediaDrm.KeyRequest.REQUEST_TYPE_RELEASE -> "release"
            ExoMediaDrm.KeyRequest.REQUEST_TYPE_NONE -> "none"
            ExoMediaDrm.KeyRequest.REQUEST_TYPE_UPDATE -> "update"
            else -> "unknown"
        }
    }
}

@UnstableApi
internal object PluginDrmSessionManagerFactory {
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun uuidFor(scheme: PluginDrmScheme): UUID = when (scheme) {
        PluginDrmScheme.WIDEVINE -> C.WIDEVINE_UUID
        PluginDrmScheme.CLEARKEY -> C.CLEARKEY_UUID
    }

    fun decodeServerCertificate(rawBase64: String?): ByteArray? {
        val cleaned = rawBase64?.replace(WHITESPACE_REGEX, "")?.takeIf { it.isNotEmpty() } ?: return null
        val standard = cleaned.replace('-', '+').replace('_', '/')
        val padded = when (standard.length % 4) {
            2 -> "$standard=="
            3 -> "$standard="
            else -> standard
        }
        return runCatching { Base64.getDecoder().decode(padded) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    internal fun createExoMediaDrmProvider(
        uuid: UUID,
        serverCertificateBytes: ByteArray?,
        metadataStore: DrmKeySessionMetadataStore?,
        baseProvider: ExoMediaDrm.Provider = FrameworkMediaDrm.DEFAULT_PROVIDER,
        diagnosticTracker: DrmSessionDiagnosticTracker? = null,
    ): ExoMediaDrm.Provider {
        if ((serverCertificateBytes == null || uuid != C.WIDEVINE_UUID) &&
            metadataStore == null &&
            diagnosticTracker == null
        ) {
            return baseProvider
        }
        return ExoMediaDrm.Provider { requestedUuid ->
            val baseDrm = try {
                baseProvider.acquireExoMediaDrm(requestedUuid)
            } catch (error: Exception) {
                diagnosticTracker?.buildAndRecordStageFailure(
                    stage = DrmOperationStage.INIT_DRM,
                    cause = error,
                    recordSummary = true,
                )
                DummyExoMediaDrm()
            }
            if (baseDrm is DummyExoMediaDrm) {
                return@Provider baseDrm
            }
            if (serverCertificateBytes != null &&
                requestedUuid == C.WIDEVINE_UUID &&
                baseDrm is FrameworkMediaDrm
            ) {
                try {
                    baseDrm.setPropertyByteArray("serviceCertificate", serverCertificateBytes)
                    diagnosticTracker?.recordStageEvent(
                        stage = DrmOperationStage.INIT_DRM,
                        outcome = "serviceCertificate_ok",
                        level = PluginLogLevel.DEBUG,
                    )
                } catch (error: Exception) {
                    diagnosticTracker?.recordStageEvent(
                        stage = DrmOperationStage.INIT_DRM,
                        outcome = "serviceCertificate_error:${error.javaClass.simpleName}",
                        level = PluginLogLevel.WARN,
                    )
                }
            }
            if (metadataStore != null || diagnosticTracker != null) {
                ObservingExoMediaDrm(
                    delegate = baseDrm,
                    metadataStore = metadataStore,
                    tracker = diagnosticTracker,
                )
            } else {
                baseDrm
            }
        }
    }

    fun create(
        drmConfig: PluginDrmConfig,
        callback: MediaDrmCallback,
        loadErrorHandlingPolicy: LoadErrorHandlingPolicy = PluginDrmLoadErrorHandlingPolicy(),
        metadataStore: DrmKeySessionMetadataStore? = null,
        diagnosticTracker: DrmSessionDiagnosticTracker? = null,
    ): DrmSessionManager {
        val uuid = uuidFor(drmConfig.scheme)
        val serverCertificateBytes = decodeServerCertificate(drmConfig.serverCertificateBase64)
        val provider = createExoMediaDrmProvider(
            uuid = uuid,
            serverCertificateBytes = serverCertificateBytes,
            metadataStore = metadataStore,
            diagnosticTracker = diagnosticTracker,
        )
        return DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(uuid, provider)
            .setMultiSession(drmConfig.multiSession)
            .setSessionKeepaliveMs(C.TIME_UNSET)
            .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
            .build(callback)
    }
}
