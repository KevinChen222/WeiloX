package com.amplayer.navidrome.core.pluginruntime.http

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
