package com.amplayer.navidrome.core.pluginruntime.security

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

@Serializable
internal data class PersistedCookieRecord(
    val name: String,
    val value: String,
    val domain: String,
    val path: String = "/",
    val expiresAtMs: Long = MAX_COOKIE_EXPIRY_MS,
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
    val hostOnly: Boolean = false,
    val sameSite: String? = null,
    val updatedAtMs: Long = 0L,
) {
    fun storageKey(): String = "${domain.lowercase(Locale.ROOT)}|$path|$name"

    fun isExpired(nowMs: Long): Boolean = expiresAtMs <= nowMs

    fun matches(url: HttpUrl, nowMs: Long): Boolean {
        if (isExpired(nowMs)) return false
        if (secure && !url.isHttps) return false
        val urlHost = url.host.lowercase(Locale.ROOT)
        val cookieDomain = domain.lowercase(Locale.ROOT)
        val domainMatches = if (hostOnly) {
            urlHost == cookieDomain
        } else {
            urlHost == cookieDomain || urlHost.endsWith(".$cookieDomain")
        }
        if (!domainMatches) return false
        val urlPath = url.encodedPath
        if (urlPath == path) return true
        if (urlPath.startsWith(path)) {
            if (path.endsWith("/")) return true
            if (urlPath.getOrNull(path.length) == '/') return true
        }
        return false
    }

    fun toOkHttpCookie(): Cookie? = runCatching {
        Cookie.Builder()
            .name(name)
            .value(value)
            .apply {
                if (hostOnly) hostOnlyDomain(domain) else domain(domain)
            }
            .path(path)
            .expiresAt(expiresAtMs.coerceAtMost(MAX_COOKIE_EXPIRY_MS))
            .apply {
                if (secure) secure()
                if (httpOnly) httpOnly()
            }
            .build()
    }.getOrNull()

    companion object {
        const val MAX_COOKIE_EXPIRY_MS: Long = 253_402_300_799_999L

        fun fromOkHttpCookie(
            cookie: Cookie,
            updatedAtMs: Long = 0L,
            sameSite: String? = null,
        ): PersistedCookieRecord {
            val isHostPrefix = cookie.name.startsWith("__Host-")
            val isSecurePrefix = isHostPrefix || cookie.name.startsWith("__Secure-")
            return PersistedCookieRecord(
                name = cookie.name,
                value = cookie.value,
                domain = cookie.domain.lowercase(Locale.ROOT),
                path = if (isHostPrefix) "/" else cookie.path,
                expiresAtMs = if (cookie.persistent) cookie.expiresAt else MAX_COOKIE_EXPIRY_MS,
                secure = cookie.secure || isSecurePrefix,
                httpOnly = cookie.httpOnly,
                hostOnly = cookie.hostOnly || isHostPrefix,
                sameSite = sameSite,
                updatedAtMs = updatedAtMs,
            )
        }
    }
}

@Serializable
private data class PersistedCookieJarEnvelope(
    val version: Int = 1,
    val cookies: List<PersistedCookieRecord> = emptyList(),
)

/**
 * Per-plugin RFC-6265 [CookieJar] backed by [PluginEncryptedFileStore].
 *
 * Isolates cookies strictly per `pluginId`, never shares cookies with Subsonic or other plugins,
 * and supports explicit cookie import from WebView (`webAuth`) and QR (`qrAuth`) login flows.
 */
class PluginEncryptedCookieJar(
    private val pluginId: String,
    private val store: PluginEncryptedFileStore,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : CookieJar {

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private var loaded: Boolean = false
    private val records = LinkedHashMap<String, PersistedCookieRecord>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        synchronized(lock) {
            ensureLoadedLocked()
            val now = clockMs()
            var changed = false
            for (cookie in cookies) {
                val record = PersistedCookieRecord.fromOkHttpCookie(cookie, updatedAtMs = now)
                val key = record.storageKey()
                if (cookie.expiresAt <= now) {
                    if (records.remove(key) != null) changed = true
                } else {
                    val previous = records.remove(key)
                    val mergedRecord = if (record.sameSite == null && previous?.sameSite != null) {
                        record.copy(sameSite = previous.sameSite)
                    } else {
                        record
                    }
                    records[key] = mergedRecord
                    if (previous == null ||
                        previous.value != mergedRecord.value ||
                        previous.expiresAtMs != mergedRecord.expiresAtMs ||
                        previous.secure != mergedRecord.secure ||
                        previous.httpOnly != mergedRecord.httpOnly ||
                        previous.hostOnly != mergedRecord.hostOnly ||
                        previous.sameSite != mergedRecord.sameSite
                    ) {
                        changed = true
                    }
                }
            }
            if (changed) {
                pruneExpiredLocked(now)
                persistLocked()
            }
        }
    }

    /**
     * Records `SameSite` attributes from raw `Set-Cookie` response headers onto persisted cookie
     * records so `Strict`/`Lax`/`None` metadata survives across app restarts.
     */
    fun recordSameSiteAttributes(url: HttpUrl, setCookieHeaders: List<String>) {
        if (setCookieHeaders.isEmpty()) return
        synchronized(lock) {
            ensureLoadedLocked()
            var changed = false
            for (rawHeader in setCookieHeaders) {
                val parsedCookie = Cookie.parse(url, rawHeader) ?: continue
                val sameSite = extractSameSiteAttribute(rawHeader) ?: continue
                val key = PersistedCookieRecord.fromOkHttpCookie(parsedCookie).storageKey()
                val existing = records[key] ?: continue
                if (existing.sameSite != sameSite) {
                    records[key] = existing.copy(sameSite = sameSite)
                    changed = true
                }
            }
            if (changed) {
                persistLocked()
            }
        }
    }

    internal fun snapshotRecordsForTesting(): List<PersistedCookieRecord> = synchronized(lock) {
        ensureLoadedLocked()
        records.values.toList()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        synchronized(lock) {
            ensureLoadedLocked()
            val now = clockMs()
            val removedExpired = pruneExpiredLocked(now)
            if (removedExpired) {
                persistLocked()
            }
            val bestByName = LinkedHashMap<String, Pair<Int, PersistedCookieRecord>>()
            var index = 0
            for (record in records.values) {
                val idx = index++
                if (!record.matches(url, now)) continue
                val existing = bestByName[record.name]
                if (existing == null || isPreferredOver(record, idx, existing.second, existing.first)) {
                    bestByName[record.name] = idx to record
                }
            }
            return bestByName.values.mapNotNull { (_, record) -> record.toOkHttpCookie() }
        }
    }

    fun importCookies(
        cookiesByDomain: Map<String, Map<String, String>>,
        rawCookieHeader: String? = null,
        defaultDomains: List<String> = emptyList(),
        clearBeforeImport: Boolean = false,
    ) {
        synchronized(lock) {
            ensureLoadedLocked()
            val now = clockMs()
            var changed = false
            if (clearBeforeImport && records.isNotEmpty()) {
                records.clear()
                changed = true
            }

            val normalizedByDomain = LinkedHashMap<String, LinkedHashMap<String, String>>()
            for ((rawDomain, nameValues) in cookiesByDomain) {
                val normalizedDomain = normalizeCookieDomain(rawDomain) ?: continue
                val bucket = normalizedByDomain.getOrPut(normalizedDomain) { LinkedHashMap() }
                for ((rawName, rawValue) in nameValues) {
                    val name = rawName.trim()
                    if (name.isEmpty()) continue
                    bucket[name] = rawValue.trim()
                }
            }

            val importedByDomainNames = HashSet<String>()
            val sortedDomains = normalizedByDomain.keys.sortedBy { it.length }
            for (domain in sortedDomains) {
                val nameValues = normalizedByDomain[domain].orEmpty()
                for ((name, value) in nameValues) {
                    importedByDomainNames.add(name)
                    val coveredByParent = sortedDomains.any { parent ->
                        parent.length < domain.length &&
                            domain.endsWith(".$parent") &&
                            normalizedByDomain[parent]?.get(name) == value
                    }
                    if (coveredByParent) continue
                    val isHostPrefix = name.startsWith("__Host-")
                    val isSecurePrefix = isHostPrefix || name.startsWith("__Secure-")
                    if (!isHostPrefix && removeCoveredSubdomainRecordsLocked(parentDomain = domain, cookieName = name)) {
                        changed = true
                    }
                    val record = PersistedCookieRecord(
                        name = name,
                        value = value,
                        domain = domain,
                        path = "/",
                        expiresAtMs = PersistedCookieRecord.MAX_COOKIE_EXPIRY_MS,
                        secure = isSecurePrefix,
                        httpOnly = false,
                        hostOnly = isHostPrefix,
                        updatedAtMs = now,
                    )
                    if (putRecordLocked(record)) {
                        changed = true
                    }
                }
            }

            if (!rawCookieHeader.isNullOrBlank()) {
                val parsedPairs = parseCookieHeaderPairs(rawCookieHeader)
                val rawTargetDomains = defaultDomains
                    .mapNotNull(::normalizeCookieDomain)
                    .ifEmpty { normalizedByDomain.keys.toList() }
                val targetDomains = collapseRedundantSubdomains(rawTargetDomains)
                for (domain in targetDomains) {
                    for ((name, value) in parsedPairs) {
                        // Never let a flattened rawCookieHeader clobber domain-scoped cookies already
                        // supplied via cookiesByDomain.
                        if (name in importedByDomainNames) continue
                        val isHostPrefix = name.startsWith("__Host-")
                        val isSecurePrefix = isHostPrefix || name.startsWith("__Secure-")
                        if (!isHostPrefix && removeCoveredSubdomainRecordsLocked(parentDomain = domain, cookieName = name)) {
                            changed = true
                        }
                        val record = PersistedCookieRecord(
                            name = name,
                            value = value,
                            domain = domain,
                            path = "/",
                            expiresAtMs = PersistedCookieRecord.MAX_COOKIE_EXPIRY_MS,
                            secure = isSecurePrefix,
                            httpOnly = false,
                            hostOnly = isHostPrefix,
                            updatedAtMs = now,
                        )
                        if (putRecordLocked(record)) {
                            changed = true
                        }
                    }
                }
            }

            if (changed) {
                persistLocked()
            }
        }
    }

    private fun putRecordLocked(record: PersistedCookieRecord): Boolean {
        val key = record.storageKey()
        val previous = records.remove(key)
        records[key] = record
        return previous == null ||
            previous.value != record.value ||
            previous.expiresAtMs != record.expiresAtMs ||
            previous.secure != record.secure ||
            previous.httpOnly != record.httpOnly ||
            previous.hostOnly != record.hostOnly ||
            previous.sameSite != record.sameSite
    }

    private fun removeCoveredSubdomainRecordsLocked(parentDomain: String, cookieName: String): Boolean {
        var removed = false
        val iterator = records.entries.iterator()
        while (iterator.hasNext()) {
            val rec = iterator.next().value
            if (!rec.hostOnly &&
                rec.path == "/" &&
                rec.name == cookieName &&
                rec.domain.endsWith(".$parentDomain")
            ) {
                iterator.remove()
                removed = true
            }
        }
        return removed
    }

    private fun isPreferredOver(
        candidate: PersistedCookieRecord,
        candidateIdx: Int,
        incumbent: PersistedCookieRecord,
        incumbentIdx: Int,
    ): Boolean {
        if (candidate.hostOnly != incumbent.hostOnly) return candidate.hostOnly
        if (candidate.domain.length != incumbent.domain.length) {
            return candidate.domain.length > incumbent.domain.length
        }
        if (candidate.path.length != incumbent.path.length) {
            return candidate.path.length > incumbent.path.length
        }
        if (candidate.updatedAtMs != incumbent.updatedAtMs) {
            return candidate.updatedAtMs > incumbent.updatedAtMs
        }
        return candidateIdx > incumbentIdx
    }

    fun snapshotCookieMap(): Map<String, String> = synchronized(lock) {
        ensureLoadedLocked()
        val now = clockMs()
        val result = LinkedHashMap<String, String>()
        for (record in records.values) {
            if (!record.isExpired(now)) {
                result[record.name] = record.value
            }
        }
        result
    }

    fun snapshotCookieHeaderForDomains(domains: List<String>): String = synchronized(lock) {
        ensureLoadedLocked()
        val now = clockMs()
        val normalizedTargets = domains.mapNotNull(::normalizeCookieDomain)
        val matched = LinkedHashMap<String, String>()
        for (record in records.values) {
            if (record.isExpired(now)) continue
            val matches = normalizedTargets.isEmpty() || normalizedTargets.any { target ->
                target == record.domain || target.endsWith(".${record.domain}") || record.domain.endsWith(".$target")
            }
            if (matches) {
                matched[record.name] = record.value
            }
        }
        matched.entries.joinToString("; ") { (k, v) -> "$k=$v" }
    }

    fun clear() {
        synchronized(lock) {
            loaded = true
            records.clear()
            store.deleteFile(pluginId, COOKIES_FILE_NAME)
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val raw = store.readDecryptedText(pluginId, COOKIES_FILE_NAME) ?: return
        val envelope = runCatching {
            json.decodeFromString(PersistedCookieJarEnvelope.serializer(), raw)
        }.getOrNull() ?: return
        val now = clockMs()
        records.clear()
        for (record in envelope.cookies) {
            if (!record.isExpired(now)) {
                records[record.storageKey()] = record
            }
        }
    }

    private fun pruneExpiredLocked(nowMs: Long): Boolean {
        val iterator = records.entries.iterator()
        var removed = false
        while (iterator.hasNext()) {
            if (iterator.next().value.isExpired(nowMs)) {
                iterator.remove()
                removed = true
            }
        }
        return removed
    }

    private fun persistLocked() {
        val payload = json.encodeToString(
            PersistedCookieJarEnvelope.serializer(),
            PersistedCookieJarEnvelope(cookies = records.values.toList()),
        )
        store.writeEncryptedText(pluginId, COOKIES_FILE_NAME, payload)
    }

    companion object {
        internal const val COOKIES_FILE_NAME = "cookies.enc"

        internal fun normalizeCookieDomain(raw: String): String? {
            var cleaned = raw.trim().lowercase(Locale.ROOT)
            if (cleaned.isEmpty()) return null
            if (cleaned.contains("://")) {
                cleaned = cleaned.substringAfter("://")
            }
            cleaned = cleaned.substringBefore('/').substringBefore(':').trimStart('.')
            return cleaned.takeIf { it.isNotEmpty() }
        }

        internal fun collapseRedundantSubdomains(domains: Collection<String>): List<String> {
            val unique = domains.mapNotNull(::normalizeCookieDomain).distinct()
            return unique.filter { candidate ->
                unique.none { other ->
                    other != candidate && candidate.endsWith(".$other")
                }
            }
        }

        internal fun extractSameSiteAttribute(rawSetCookie: String): String? {
            val segments = rawSetCookie.split(';')
            for (i in 1 until segments.size) {
                val trimmed = segments[i].trim()
                val eqIdx = trimmed.indexOf('=')
                if (eqIdx <= 0) continue
                if (trimmed.substring(0, eqIdx).trim().equals("samesite", ignoreCase = true)) {
                    val value = trimmed.substring(eqIdx + 1).trim().lowercase(Locale.ROOT)
                    return when (value) {
                        "strict" -> "Strict"
                        "lax" -> "Lax"
                        "none" -> "None"
                        else -> null
                    }
                }
            }
            return null
        }

        internal fun parseCookieHeaderPairs(rawHeader: String): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            val ignoredAttributes = setOf(
                "path", "domain", "expires", "max-age", "secure", "httponly", "samesite", "priority",
            )
            for (segment in rawHeader.split(';')) {
                val trimmed = segment.trim()
                val eqIndex = trimmed.indexOf('=')
                if (eqIndex <= 0) continue
                val name = trimmed.substring(0, eqIndex).trim()
                val value = trimmed.substring(eqIndex + 1).trim()
                if (name.isEmpty() || name.lowercase(Locale.ROOT) in ignoredAttributes) continue
                result[name] = value
            }
            return result
        }
    }
}

/**
 * Registry of per-plugin encrypted [PluginEncryptedCookieJar] instances.
 */
class PluginCookieJarRegistry(
    private val store: PluginEncryptedFileStore,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val jars = ConcurrentHashMap<String, PluginEncryptedCookieJar>()

    fun cookieJarFor(pluginId: String): PluginEncryptedCookieJar =
        jars.computeIfAbsent(pluginId) { PluginEncryptedCookieJar(it, store, clockMs) }

    fun clearPlugin(pluginId: String) {
        jars[pluginId]?.clear()
        jars.remove(pluginId)
        store.deleteFile(pluginId, PluginEncryptedCookieJar.COOKIES_FILE_NAME)
    }
}
