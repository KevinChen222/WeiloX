package com.amplayer.navidrome.core.pluginruntime.security

import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * Atomic file-based encrypted storage rooted in `context.noBackupFilesDir` so plugin cookies,
 * `userVariables`, and auth profiles are never included in Android Auto Backup or cloud backups.
 */
class PluginEncryptedFileStore(
    private val rootDir: File,
    private val cipher: PluginSecretCipher,
) {
    private val locks = ConcurrentHashMap<String, Any>()

    fun readDecryptedText(pluginId: String, fileName: String): String? {
        val lock = lockFor(pluginId)
        synchronized(lock) {
            val file = pluginFile(pluginId, fileName)
            if (!file.isFile) return null
            val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.trim()
            if (raw.isNullOrEmpty()) return null
            return runCatching { cipher.decrypt(raw) }.getOrNull()
        }
    }

    fun writeEncryptedText(pluginId: String, fileName: String, plaintext: String) {
        val lock = lockFor(pluginId)
        synchronized(lock) {
            val dir = pluginDir(pluginId)
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, sanitizeFileName(fileName))
            val encrypted = cipher.encrypt(plaintext)
            atomicWriteText(target, encrypted)
        }
    }

    fun deleteFile(pluginId: String, fileName: String) {
        val lock = lockFor(pluginId)
        synchronized(lock) {
            pluginFile(pluginId, fileName).delete()
        }
    }

    fun deletePluginDirectory(pluginId: String) {
        val lock = lockFor(pluginId)
        synchronized(lock) {
            pluginDir(pluginId).deleteRecursively()
        }
    }

    fun readPlainText(relativePath: String): String? {
        val file = resolveSafeRelative(relativePath)
        if (!file.isFile) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    fun writePlainText(relativePath: String, content: String) {
        val file = resolveSafeRelative(relativePath)
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        atomicWriteText(file, content)
    }

    fun deletePlainFile(relativePath: String) {
        resolveSafeRelative(relativePath).delete()
    }

    private fun lockFor(pluginId: String): Any =
        locks.computeIfAbsent(sanitizeSegment(pluginId)) { Any() }

    private fun pluginDir(pluginId: String): File =
        File(File(rootDir, "secrets"), sanitizeSegment(pluginId))

    private fun pluginFile(pluginId: String, fileName: String): File =
        File(pluginDir(pluginId), sanitizeFileName(fileName))

    private fun resolveSafeRelative(relativePath: String): File {
        val cleaned = relativePath.trimStart('/').replace('\\', '/')
        require(!cleaned.contains("..")) { "Relative path must not traverse parent directories" }
        return File(rootDir, cleaned)
    }

    private fun atomicWriteText(target: File, content: String) {
        val parent = target.parentFile ?: rootDir
        if (!parent.exists()) parent.mkdirs()
        val temp = File(parent, "${target.name}.tmp.${System.nanoTime()}")
        try {
            temp.writeText(content, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                temp.delete()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    private companion object {
        fun sanitizeSegment(raw: String): String {
            val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
            require(cleaned.isNotEmpty() && cleaned != "." && cleaned != "..") {
                "Invalid plugin storage identifier"
            }
            return cleaned
        }

        fun sanitizeFileName(raw: String): String {
            val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
            require(cleaned.isNotEmpty() && cleaned != "." && cleaned != "..") {
                "Invalid file name"
            }
            return cleaned
        }
    }
}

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

        fun fromOkHttpCookie(cookie: Cookie): PersistedCookieRecord = PersistedCookieRecord(
            name = cookie.name,
            value = cookie.value,
            domain = cookie.domain.lowercase(Locale.ROOT),
            path = cookie.path,
            expiresAtMs = if (cookie.persistent) cookie.expiresAt else MAX_COOKIE_EXPIRY_MS,
            secure = cookie.secure,
            httpOnly = cookie.httpOnly,
            hostOnly = cookie.hostOnly,
        )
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
                val record = PersistedCookieRecord.fromOkHttpCookie(cookie)
                val key = record.storageKey()
                if (cookie.expiresAt <= now) {
                    if (records.remove(key) != null) changed = true
                } else {
                    val previous = records.put(key, record)
                    if (previous != record) changed = true
                }
            }
            if (changed) {
                pruneExpiredLocked(now)
                persistLocked()
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        synchronized(lock) {
            ensureLoadedLocked()
            val now = clockMs()
            val removedExpired = pruneExpiredLocked(now)
            if (removedExpired) {
                persistLocked()
            }
            return records.values
                .asSequence()
                .filter { it.matches(url, now) }
                .mapNotNull { it.toOkHttpCookie() }
                .toList()
        }
    }

    /**
     * Imports cookies captured from an isolated WebView (`webAuth`) or returned by `qrAuth.pollQr`.
     */
    fun importCookies(
        cookiesByDomain: Map<String, Map<String, String>>,
        rawCookieHeader: String? = null,
        defaultDomains: List<String> = emptyList(),
    ) {
        synchronized(lock) {
            ensureLoadedLocked()
            var changed = false

            for ((rawDomain, nameValues) in cookiesByDomain) {
                val normalizedDomain = normalizeCookieDomain(rawDomain) ?: continue
                for ((rawName, rawValue) in nameValues) {
                    val name = rawName.trim()
                    if (name.isEmpty()) continue
                    val record = PersistedCookieRecord(
                        name = name,
                        value = rawValue.trim(),
                        domain = normalizedDomain,
                        path = "/",
                        expiresAtMs = PersistedCookieRecord.MAX_COOKIE_EXPIRY_MS,
                        secure = false,
                        httpOnly = false,
                        hostOnly = false,
                    )
                    if (records.put(record.storageKey(), record) != record) {
                        changed = true
                    }
                }
            }

            if (!rawCookieHeader.isNullOrBlank()) {
                val parsedPairs = parseCookieHeaderPairs(rawCookieHeader)
                val targetDomains = defaultDomains
                    .mapNotNull(::normalizeCookieDomain)
                    .ifEmpty { cookiesByDomain.keys.mapNotNull(::normalizeCookieDomain) }
                    .distinct()
                for (domain in targetDomains) {
                    for ((name, value) in parsedPairs) {
                        val record = PersistedCookieRecord(
                            name = name,
                            value = value,
                            domain = domain,
                            path = "/",
                            expiresAtMs = PersistedCookieRecord.MAX_COOKIE_EXPIRY_MS,
                            secure = false,
                            httpOnly = false,
                            hostOnly = false,
                        )
                        if (records.put(record.storageKey(), record) != record) {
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

    /**
     * Returns all non-expired cookies currently stored for this plugin as `(name -> value)`.
     */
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
        private const val COOKIES_FILE_NAME = "cookies.enc"

        internal fun normalizeCookieDomain(raw: String): String? {
            var cleaned = raw.trim().lowercase(Locale.ROOT)
            if (cleaned.isEmpty()) return null
            if (cleaned.contains("://")) {
                cleaned = cleaned.substringAfter("://")
            }
            cleaned = cleaned.substringBefore('/').substringBefore(':').trimStart('.')
            return cleaned.takeIf { it.isNotEmpty() }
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
        store.deleteFile(pluginId, "cookies.enc")
    }
}

/**
 * Per-plugin encrypted key-value store for MusicFree `userVariables` exposed via `env.getUserVariables()`.
 */
class PluginUserVariablesStore(
    private val store: PluginEncryptedFileStore,
) {
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = HashMap<String, Map<String, String>>()

    fun getVariables(pluginId: String): Map<String, String> = synchronized(lock) {
        cache[pluginId]?.let { return LinkedHashMap(it) }
        val raw = store.readDecryptedText(pluginId, USER_VARS_FILE_NAME)
        val decoded = if (raw != null) {
            runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }
        cache[pluginId] = decoded
        LinkedHashMap(decoded)
    }

    fun saveVariables(pluginId: String, values: Map<String, String>) = synchronized(lock) {
        val cleaned = LinkedHashMap<String, String>()
        for ((k, v) in values) {
            val key = k.trim()
            if (key.isNotEmpty()) {
                cleaned[key] = v
            }
        }
        cache[pluginId] = cleaned
        store.writeEncryptedText(pluginId, USER_VARS_FILE_NAME, json.encodeToString(cleaned))
    }

    fun mergeVariables(pluginId: String, updates: Map<String, String>): Map<String, String> = synchronized(lock) {
        val merged = LinkedHashMap(getVariables(pluginId))
        for ((k, v) in updates) {
            val key = k.trim()
            if (key.isEmpty()) continue
            if (v.isEmpty()) {
                merged.remove(key)
            } else {
                merged[key] = v
            }
        }
        cache[pluginId] = merged
        store.writeEncryptedText(pluginId, USER_VARS_FILE_NAME, json.encodeToString(merged))
        LinkedHashMap(merged)
    }

    fun removeKeys(pluginId: String, keys: Collection<String>) = synchronized(lock) {
        val current = LinkedHashMap(getVariables(pluginId))
        var changed = false
        for (key in keys) {
            if (current.remove(key) != null) changed = true
        }
        if (changed) {
            cache[pluginId] = current
            store.writeEncryptedText(pluginId, USER_VARS_FILE_NAME, json.encodeToString(current))
        }
    }

    fun clearVariables(pluginId: String) = synchronized(lock) {
        cache.remove(pluginId)
        store.deleteFile(pluginId, USER_VARS_FILE_NAME)
    }

    private companion object {
        const val USER_VARS_FILE_NAME = "user_variables.enc"
    }
}
