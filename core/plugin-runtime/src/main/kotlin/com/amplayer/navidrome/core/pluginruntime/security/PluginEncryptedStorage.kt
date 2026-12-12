package com.amplayer.navidrome.core.pluginruntime.security

import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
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

    fun readPlainBytes(relativePath: String): ByteArray? {
        val file = resolveSafeRelative(relativePath)
        if (!file.isFile) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    fun writePlainBytes(relativePath: String, bytes: ByteArray) {
        val file = resolveSafeRelative(relativePath)
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        atomicWriteBytes(file, bytes)
    }

    fun deletePlainFile(relativePath: String) {
        resolveSafeRelative(relativePath).delete()
    }

    fun deletePlainDirectory(relativePath: String) {
        val cleaned = relativePath.trim().trimStart('/').trimEnd('/').replace('\\', '/')
        require(cleaned.isNotEmpty() && !cleaned.contains("..")) {
            "Relative directory path must be a non-empty child path"
        }
        val target = resolveSafeRelative(cleaned)
        if (target.canonicalFile == rootDir.canonicalFile) {
            throw IllegalArgumentException("Refusing to delete plugin storage root directory")
        }
        if (target.exists()) {
            target.deleteRecursively()
        }
    }

    fun resolvePlainFile(relativePath: String): File = resolveSafeRelative(relativePath)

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
        atomicWriteBytes(target, content.toByteArray(Charsets.UTF_8))
    }

    private fun atomicWriteBytes(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: rootDir
        if (!parent.exists()) parent.mkdirs()
        val temp = File(parent, "${target.name}.tmp.${System.nanoTime()}")
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(target)) {
                target.writeBytes(bytes)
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

        fun fromOkHttpCookie(cookie: Cookie, updatedAtMs: Long = 0L): PersistedCookieRecord = PersistedCookieRecord(
            name = cookie.name,
            value = cookie.value,
            domain = cookie.domain.lowercase(Locale.ROOT),
            path = cookie.path,
            expiresAtMs = if (cookie.persistent) cookie.expiresAt else MAX_COOKIE_EXPIRY_MS,
            secure = cookie.secure,
            httpOnly = cookie.httpOnly,
            hostOnly = cookie.hostOnly,
            updatedAtMs = updatedAtMs,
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
                val record = PersistedCookieRecord.fromOkHttpCookie(cookie, updatedAtMs = now)
                val key = record.storageKey()
                if (cookie.expiresAt <= now) {
                    if (records.remove(key) != null) changed = true
                } else {
                    val previous = records.remove(key)
                    records[key] = record
                    if (previous == null ||
                        previous.value != record.value ||
                        previous.expiresAtMs != record.expiresAtMs ||
                        previous.secure != record.secure ||
                        previous.httpOnly != record.httpOnly ||
                        previous.hostOnly != record.hostOnly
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

    /**
     * Imports cookies captured from an isolated WebView (`webAuth`) or returned by `qrAuth.pollQr`.
     *
     * Collapses redundant subdomains covered by a parent domain (`sub.endsWith(".$parent")`) so
     * multi-domain auth imports never cause duplicate `Cookie` headers or stale subdomain pinning.
     * Pass [clearBeforeImport] = `true` to atomically replace stale session cookies (e.g. fresh QR
     * `AUTHORIZED` login).
     */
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

            // Process parent (shorter) domains before subdomains so redundant subdomain copies are skipped.
            val sortedDomains = normalizedByDomain.keys.sortedBy { it.length }
            for (domain in sortedDomains) {
                val nameValues = normalizedByDomain[domain].orEmpty()
                for ((name, value) in nameValues) {
                    val coveredByParent = sortedDomains.any { parent ->
                        parent.length < domain.length &&
                            domain.endsWith(".$parent") &&
                            normalizedByDomain[parent]?.get(name) == value
                    }
                    if (coveredByParent) continue
                    if (removeCoveredSubdomainRecordsLocked(parentDomain = domain, cookieName = name)) {
                        changed = true
                    }
                    val record = PersistedCookieRecord(
                        name = name,
                        value = value,
                        domain = domain,
                        path = "/",
                        expiresAtMs = PersistedCookieRecord.MAX_COOKIE_EXPIRY_MS,
                        secure = false,
                        httpOnly = false,
                        hostOnly = false,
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
                        if (removeCoveredSubdomainRecordsLocked(parentDomain = domain, cookieName = name)) {
                            changed = true
                        }
                        val record = PersistedCookieRecord(
                            name = name,
                            value = value,
                            domain = domain,
                            path = "/",
                            expiresAtMs = PersistedCookieRecord.MAX_COOKIE_EXPIRY_MS,
                            secure = false,
                            httpOnly = false,
                            hostOnly = false,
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
            previous.hostOnly != record.hostOnly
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

        internal fun collapseRedundantSubdomains(domains: Collection<String>): List<String> {
            val unique = domains.mapNotNull(::normalizeCookieDomain).distinct()
            return unique.filter { candidate ->
                unique.none { other ->
                    other != candidate && candidate.endsWith(".$other")
                }
            }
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

/**
 * Per-plugin AES-256-GCM encrypted general KV store (`kv_storage.enc`) exposed to sandboxed
 * scripts as `env.storage.{get,set,remove,keys}()` and referenced by declarative `requestHeaders`
 * via `{storage:<key>}`.
 *
 * Stored in `noBackupFilesDir/weilox_plugins/secrets/<pluginId>/kv_storage.enc` (never backed up,
 * never exported in Backup v5, completely wiped on plugin uninstall).
 *
 * Enforces hard per-plugin quotas:
 * - Total serialized UTF-8 size <= `256 KiB` ([MAX_TOTAL_BYTES])
 * - Per-key serialized UTF-8 size <= `64 KiB` ([MAX_VALUE_BYTES])
 * - Maximum keys <= `128` ([MAX_KEYS])
 */
class PluginEncryptedStorage(
    private val store: PluginEncryptedFileStore,
) {
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val cache = HashMap<String, LinkedHashMap<String, JsonElement>>()

    fun getAll(pluginId: String): Map<String, JsonElement> = synchronized(lock) {
        LinkedHashMap(loadLocked(pluginId))
    }

    fun getSnapshotJson(pluginId: String): String = synchronized(lock) {
        val current = loadLocked(pluginId)
        if (current.isEmpty()) return@synchronized "{}"
        json.encodeToString(JsonObject.serializer(), JsonObject(current))
    }

    fun getString(pluginId: String, key: String): String? = synchronized(lock) {
        val cleanedKey = key.trim()
        if (cleanedKey.isEmpty()) return@synchronized null
        val elem = loadLocked(pluginId)[cleanedKey] ?: return@synchronized null
        when (elem) {
            is JsonNull -> null
            is JsonPrimitive -> elem.contentOrNull
            else -> json.encodeToString(JsonElement.serializer(), elem)
        }
    }

    fun set(pluginId: String, key: String, value: JsonElement) = synchronized(lock) {
        val cleanedKey = key.trim()
        require(cleanedKey.isNotEmpty()) { "Storage key must not be blank" }
        require(cleanedKey.length <= MAX_KEY_LENGTH) { "Storage key exceeds $MAX_KEY_LENGTH characters" }
        val encodedValue = json.encodeToString(JsonElement.serializer(), value)
        require(encodedValue.toByteArray(Charsets.UTF_8).size <= MAX_VALUE_BYTES) {
            "Storage value for '$cleanedKey' exceeds $MAX_VALUE_BYTES bytes limit"
        }
        val next = LinkedHashMap(loadLocked(pluginId))
        if (cleanedKey !in next && next.size >= MAX_KEYS) {
            throw IllegalArgumentException("Storage key limit ($MAX_KEYS) exceeded for plugin '$pluginId'")
        }
        next[cleanedKey] = value
        persistValidatedLocked(pluginId, next)
    }

    fun remove(pluginId: String, key: String) = synchronized(lock) {
        val cleanedKey = key.trim()
        if (cleanedKey.isEmpty()) return@synchronized
        val next = LinkedHashMap(loadLocked(pluginId))
        if (next.remove(cleanedKey) != null) {
            persistValidatedLocked(pluginId, next)
        }
    }

    /**
     * Atomically applies a dirty patch emitted by `sandbox_bootstrap.js` (`{"set":{...},"remove":[...]}`).
     * Throws [IllegalArgumentException] without corrupting persisted data if any quota is exceeded.
     */
    fun applyPatchJson(pluginId: String, patchJson: String?) {
        if (patchJson.isNullOrBlank()) return
        val patchObj = runCatching { json.parseToJsonElement(patchJson).jsonObject }.getOrNull() ?: return
        val setObj = patchObj["set"] as? JsonObject
        val removeArr = patchObj["remove"] as? JsonArray
        if ((setObj == null || setObj.isEmpty()) && (removeArr == null || removeArr.isEmpty())) return

        synchronized(lock) {
            val next = LinkedHashMap(loadLocked(pluginId))
            var changed = false

            if (removeArr != null) {
                for (elem in removeArr) {
                    val key = (elem as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    if (key.isNotEmpty() && next.remove(key) != null) {
                        changed = true
                    }
                }
            }

            if (setObj != null) {
                for ((rawKey, value) in setObj) {
                    val key = rawKey.trim()
                    require(key.isNotEmpty() && key.length <= MAX_KEY_LENGTH) {
                        "Invalid storage key length"
                    }
                    val valueBytes = json.encodeToString(JsonElement.serializer(), value)
                        .toByteArray(Charsets.UTF_8).size
                    require(valueBytes <= MAX_VALUE_BYTES) {
                        "Storage value for '$key' exceeds $MAX_VALUE_BYTES bytes limit"
                    }
                    if (key !in next && next.size >= MAX_KEYS) {
                        throw IllegalArgumentException("Storage key limit ($MAX_KEYS) exceeded for plugin '$pluginId'")
                    }
                    val prev = next[key]
                    if (prev != value) {
                        next[key] = value
                        changed = true
                    }
                }
            }

            if (changed) {
                persistValidatedLocked(pluginId, next)
            }
        }
    }

    fun clear(pluginId: String) = synchronized(lock) {
        cache.remove(pluginId)
        store.deleteFile(pluginId, KV_STORAGE_FILE_NAME)
    }

    private fun loadLocked(pluginId: String): LinkedHashMap<String, JsonElement> {
        cache[pluginId]?.let { return it }
        val raw = store.readDecryptedText(pluginId, KV_STORAGE_FILE_NAME)
        val decoded = LinkedHashMap<String, JsonElement>()
        if (!raw.isNullOrBlank()) {
            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            if (obj != null) {
                for ((k, v) in obj) {
                    if (decoded.size >= MAX_KEYS) break
                    decoded[k] = v
                }
            }
        }
        cache[pluginId] = decoded
        return decoded
    }

    private fun persistValidatedLocked(pluginId: String, next: LinkedHashMap<String, JsonElement>) {
        require(next.size <= MAX_KEYS) { "Storage exceeds $MAX_KEYS max keys limit" }
        val serialized = json.encodeToString(JsonObject.serializer(), JsonObject(next))
        val byteLen = serialized.toByteArray(Charsets.UTF_8).size
        require(byteLen <= MAX_TOTAL_BYTES) {
            "Storage total size ($byteLen bytes) exceeds $MAX_TOTAL_BYTES bytes limit"
        }
        cache[pluginId] = next
        if (next.isEmpty()) {
            store.deleteFile(pluginId, KV_STORAGE_FILE_NAME)
        } else {
            store.writeEncryptedText(pluginId, KV_STORAGE_FILE_NAME, serialized)
        }
    }

    companion object {
        const val KV_STORAGE_FILE_NAME: String = "kv_storage.enc"
        const val MAX_TOTAL_BYTES: Int = 256 * 1024
        const val MAX_VALUE_BYTES: Int = 64 * 1024
        const val MAX_KEYS: Int = 128
        const val MAX_KEY_LENGTH: Int = 256
    }
}
