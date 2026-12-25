package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.CertificatePinMismatchException
import com.amplayer.navidrome.core.network.SelfSignedCertException
import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.tls.TofuExceptionUnwrappingInterceptor
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedCookieJar
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import okio.Buffer

internal object PluginHttpProxySupport {
    private const val MAX_RESPONSE_BYTES: Long = 8L * 1024L * 1024L
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val WEBVIEW_VERSION_MARKER_REGEX = Regex("""\s+Version/\d+(?:\.\d+)*\s+""")
    private val TEXT_MANIFEST_CONTENT_TYPES = setOf(
        "application/vnd.apple.mpegurl",
        "application/x-mpegurl",
        "audio/mpegurl",
        "audio/x-mpegurl",
        "application/dash+xml",
    )

    fun sanitizeHeaderValue(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.any { ch -> ch == '\r' || ch == '\n' || ch == '\u0000' }) return null
        return trimmed
    }

    fun formatAcceptLanguageHeader(languageTag: String, defaultAcceptLanguage: String): String {
        val norm = languageTag.trim().replace('_', '-')
        return when {
            norm.startsWith("zh-TW", ignoreCase = true) || norm.startsWith("zh-HK", ignoreCase = true) ->
                "zh-TW,zh;q=0.9,en-US;q=0.8,en;q=0.7"
            norm.startsWith("zh", ignoreCase = true) ->
                "zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7"
            norm.equals("en", ignoreCase = true) || norm.isEmpty() ->
                defaultAcceptLanguage
            else -> "$norm,en;q=0.8"
        }
    }

    fun stripWebViewMarkerFromUserAgent(rawUa: String): String = rawUa
        .replace("; wv)", ")")
        .replace("; wv;", ";")
        .replace(WEBVIEW_VERSION_MARKER_REGEX, " ")
        .trim()

    fun decodeBase64Flexible(raw: String): ByteArray {
        val cleaned = raw.replace(WHITESPACE_REGEX, "")
        if (cleaned.isEmpty()) return ByteArray(0)
        val standard = cleaned.replace('-', '+').replace('_', '/')
        val padded = when (standard.length % 4) {
            2 -> "$standard=="
            3 -> "$standard="
            else -> standard
        }
        return Base64.getDecoder().decode(padded)
    }

    fun isBinaryContentType(rawContentType: String?): Boolean {
        val ct = rawContentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() } ?: return false
        if (ct.startsWith("text/")) return false
        if (ct == "application/json" || ct.endsWith("+json")) return false
        if (ct == "application/xml" || ct.endsWith("+xml")) return false
        if (ct == "application/javascript" || ct == "application/x-javascript") return false
        if (ct == "application/x-www-form-urlencoded") return false
        if (ct in TEXT_MANIFEST_CONTENT_TYPES) return false
        return true
    }

    fun readBoundedResponseBytes(response: Response): ByteArray {
        val source = response.body.source()
        val buffer = Buffer()
        var total = 0L
        while (true) {
            val read = source.read(buffer, 16_384L)
            if (read == -1L) break
            total += read
            if (total > MAX_RESPONSE_BYTES) {
                throw IOException("Plugin HTTP response exceeded ${MAX_RESPONSE_BYTES / (1024 * 1024)} MiB limit")
            }
        }
        return buffer.readByteArray()
    }

    fun buildResponseHeaders(response: Response): Pair<Map<String, String>, Map<String, List<String>>> {
        val multiMap = LinkedHashMap<String, MutableList<String>>()
        val singleMap = LinkedHashMap<String, String>()
        for (i in 0 until response.headers.size) {
            val key = response.headers.name(i).lowercase(Locale.ROOT)
            val value = response.headers.value(i)
            multiMap.getOrPut(key) { mutableListOf() }.add(value)
        }
        for ((k, values) in multiMap) {
            singleMap[k] = if (k == "set-cookie") {
                values.joinToString("\n")
            } else {
                values.joinToString(", ")
            }
        }
        return singleMap to multiMap
    }

    fun buildMergedCookieHeader(
        targetUrl: HttpUrl,
        cookieJar: PluginEncryptedCookieJar,
        explicitOverrides: Map<String, String>,
    ): String? {
        val jarCookies = cookieJar.loadForRequest(targetUrl)
        val merged = LinkedHashMap<String, String>()
        for (c in jarCookies) {
            merged[c.name] = c.value
        }
        for ((k, v) in explicitOverrides) {
            merged[k] = v
        }
        if (merged.isEmpty()) return null
        return merged.entries.joinToString("; ") { (k, v) -> "$k=$v" }
    }

    fun createDefaultPluginOkHttpClient(): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 8
        }
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(8, 3, TimeUnit.MINUTES))
            .proxySelector(createLoopbackBypassProxySelector(ProxySelector::getDefault) {})
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    const val ERROR_CODE_CERT_UNTRUSTED: String = "CERT_UNTRUSTED"

    /**
     * Unwraps TOFU TLS trust/pin-mismatch exceptions, records [EndpointProbeStatus.CERT_UNTRUSTED]
     * on [endpointResolver] on the host side, and returns a structured [PluginHttpResponse] so
     * plugin JS receives `errorCode = "CERT_UNTRUSTED"` without ever being able to auto-trust.
     */
    fun resolveTofuFailureResponse(
        pluginId: String,
        targetUrl: HttpUrl,
        throwable: Throwable,
        endpointResolver: ServerEndpointResolver?,
    ): PluginHttpResponse? {
        val unwrapped = TofuExceptionUnwrappingInterceptor.unwrapTofuException(throwable) ?: return null
        val fingerprint: String
        val subject: String
        val issuer: String?
        when (unwrapped) {
            is SelfSignedCertException -> {
                fingerprint = unwrapped.sha256Fingerprint
                subject = unwrapped.subject
                issuer = unwrapped.issuer
            }
            is CertificatePinMismatchException -> {
                fingerprint = unwrapped.actualSha256Fingerprint
                subject = unwrapped.subject
                issuer = null
            }
            else -> return null
        }

        val urlString = targetUrl.toString()
        val cleanPluginId = pluginId.trim()
        if (endpointResolver != null && cleanPluginId.isNotEmpty()) {
            val serverId = runCatching { ServerId.forPlugin(cleanPluginId) }.getOrNull()
            if (serverId != null) {
                val endpointId = endpointResolver.findEndpointIdForUrl(serverId, urlString)
                    ?: targetUrl.host
                endpointResolver.markEndpointFailure(
                    serverId = serverId,
                    endpointId = endpointId,
                    status = EndpointProbeStatus.CERT_UNTRUSTED,
                    errorDetail = unwrapped.message,
                    untrustedCertFingerprint = fingerprint,
                    untrustedCertSubject = subject,
                    untrustedCertIssuer = issuer,
                )
            }
        }
        return PluginHttpResponse(
            status = 0,
            url = urlString,
            error = unwrapped.message ?: "Untrusted TLS certificate",
            errorCode = ERROR_CODE_CERT_UNTRUSTED,
            certFingerprint = fingerprint,
            certSubject = subject,
            certIssuer = issuer,
        )
    }

    fun hasConnectException(error: Throwable): Boolean {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur is ConnectException) return true
            cur = cur.cause
            depth++
        }
        return false
    }

    fun createLoopbackBypassProxySelector(
        delegateProvider: () -> ProxySelector?,
        onProxiesSelected: (Set<String>) -> Unit,
    ): ProxySelector = object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            val host = uri?.host
            if (host != null && HostAllowlistMatcher.isLoopbackHost(host)) {
                onProxiesSelected(emptySet())
                return listOf(Proxy.NO_PROXY)
            }
            val selected = try {
                delegateProvider()?.select(uri)
            } catch (_: RuntimeException) {
                null
            }?.takeIf { it.isNotEmpty() } ?: listOf(Proxy.NO_PROXY)
            var proxyHosts: MutableSet<String>? = null
            for (proxy in selected) {
                if (proxy.type() == Proxy.Type.DIRECT) continue
                val addr = proxy.address() as? InetSocketAddress ?: continue
                val normalized = HostAllowlistMatcher.normalizeHost(addr.hostString) ?: continue
                if (proxyHosts == null) proxyHosts = HashSet(2)
                proxyHosts.add(normalized)
            }
            onProxiesSelected(proxyHosts ?: emptySet())
            return selected
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
            val host = uri?.host
            if (host != null && HostAllowlistMatcher.isLoopbackHost(host)) return
            try {
                delegateProvider()?.connectFailed(uri, sa, ioe)
            } catch (_: RuntimeException) {
                Unit
            }
        }
    }
}
