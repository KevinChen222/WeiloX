package com.amplayer.navidrome.core.pluginruntime.http

import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Cache
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/** Redacted stats for [PluginReadOnlyHttpCacheManager]; excludes URLs, headers, cookies, and PII. */
data class PluginReadOnlyHttpCacheStats(
    val hitCount: Int = 0,
    val networkCount: Int = 0,
    val requestCount: Int = 0,
    val bytesUsed: Long = 0L,
    val openScopeCount: Int = 0,
)

internal class ScopedHttpCacheLease internal constructor(
    val cache: Cache,
    private val onRelease: () -> Unit,
) : Closeable {
    private val released = AtomicBoolean(false)
    override fun close() { if (released.compareAndSet(false, true)) onRelease() }
}

/**
 * Physically isolated, strictly read-only OkHttp disk cache manager for plugin HTTP calls.
 *
 * Maps each `(pluginId, accountScopeKey)` to
 * `<cacheRootDir>/plugin_http_cache/<sha256(pluginId)>/<sha256(accountScopeKey)>` with per-scope
 * OkHttp [Cache] cap ([maxBytesPerScope]), bounded open handles ([maxOpenCaches]), and global
 * disk budget ([maxTotalBytes]).
 */
class PluginReadOnlyHttpCacheManager(
    cacheRootDir: File,
    private val maxBytesPerScope: Long = DEFAULT_MAX_BYTES_PER_SCOPE,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    private val maxOpenCaches: Int = DEFAULT_MAX_OPEN_CACHES,
) : Closeable {

    private data class ScopeCacheKey(val pluginHash: String, val scopeHash: String)
    private class ManagedScopeCache(
        val key: ScopeCacheKey,
        val cache: Cache,
        val dir: File,
        var activeRefs: Int = 0,
        var pendingClose: Boolean = false,
        var deleteAfterClose: Boolean = false,
    )
    private data class EvictionPlan(
        val idleToClose: List<ManagedScopeCache>,
        val activeToEvict: List<ManagedScopeCache>,
        val protectedDirs: Set<File>,
    )

    private val rootDir: File = File(cacheRootDir, CACHE_ROOT_DIR_NAME)
    private val lock = Any()
    private val openCaches = LinkedHashMap<ScopeCacheKey, ManagedScopeCache>(16, 0.75f, true)
    private val drainingDirs = HashSet<File>()
    private val telemetry = PluginHttpCacheTelemetryStore()
    private var archivedHitCount: Int = 0
    private var archivedNetworkCount: Int = 0
    private var archivedRequestCount: Int = 0
    private var leaseCounter: Int = 0

    @Volatile
    internal var activeAccountScopeResolver: ((pluginId: String) -> String?)? = null

    internal fun resolveEffectiveAccountScope(
        pluginId: String,
        explicitScopeKey: String?,
        effectiveSendCookies: Boolean,
    ): String {
        if (!effectiveSendCookies) return DEFAULT_ANONYMOUS_SCOPE_KEY
        return explicitScopeKey?.trim()?.takeIf { it.isNotEmpty() }
            ?: activeAccountScopeResolver?.invoke(normalizePluginId(pluginId))?.trim()?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_ANONYMOUS_SCOPE_KEY
    }

    internal fun scopeDirectoryFor(pluginId: String, accountScopeKey: String?): File =
        File(pluginDirectoryFor(pluginId), sha256Hex(normalizeAccountScopeKey(accountScopeKey)))

    internal fun pluginDirectoryFor(pluginId: String): File =
        File(rootDir, sha256Hex(normalizePluginId(pluginId)))

    internal fun acquireScopeCache(pluginId: String, accountScopeKey: String?): ScopedHttpCacheLease? {
        if (maxBytesPerScope <= 0L || maxTotalBytes <= 0L || maxOpenCaches <= 0) return null
        val pluginHash = sha256Hex(normalizePluginId(pluginId))
        val scopeHash = sha256Hex(normalizeAccountScopeKey(accountScopeKey))
        val key = ScopeCacheKey(pluginHash, scopeHash)
        val scopeDir = File(File(rootDir, pluginHash), scopeHash)

        var evictToClose: List<ManagedScopeCache> = emptyList()
        var shouldCheckGlobalBudget = false
        val managed: ManagedScopeCache = synchronized(lock) {
            if (scopeDir in drainingDirs) return null
            val target = openCaches[key] ?: run {
                if (!scopeDir.exists() && !scopeDir.mkdirs() && !scopeDir.isDirectory) return null
                val created = ManagedScopeCache(key, Cache(scopeDir, minOf(maxBytesPerScope, maxTotalBytes)), scopeDir)
                openCaches[key] = created
                shouldCheckGlobalBudget = true
                created
            }
            target.activeRefs += 1
            leaseCounter += 1
            if (leaseCounter % GLOBAL_BUDGET_CHECK_INTERVAL == 0) shouldCheckGlobalBudget = true
            if (openCaches.size > maxOpenCaches) evictToClose = evictOverflowOpenCachesLocked(keepKey = key)
            target
        }

        evictToClose.forEach { runCatching { it.cache.close() } }
        if (shouldCheckGlobalBudget) enforceGlobalDiskBudget(protectKey = key)
        return ScopedHttpCacheLease(managed.cache) { releaseScopeCache(managed) }
    }

    private fun releaseScopeCache(entry: ManagedScopeCache) {
        var shouldClose = false
        var shouldDelete = false
        synchronized(lock) {
            entry.activeRefs = (entry.activeRefs - 1).coerceAtLeast(0)
            if (entry.activeRefs == 0 && entry.pendingClose) {
                shouldClose = true; shouldDelete = entry.deleteAfterClose
                if (!shouldDelete) archiveStatsLocked(entry.cache)
            }
        }
        if (shouldClose) runCatching { entry.cache.close() }
        if (shouldDelete) {
            runCatching { entry.dir.deleteRecursively() }
            pruneEmptyParentDir(entry.dir.parentFile)
            synchronized(lock) { drainingDirs.remove(entry.dir) }
        }
    }

    fun clearScope(pluginId: String, accountScopeKey: String?): Long {
        val normPlugin = normalizePluginId(pluginId); val pluginHash = sha256Hex(normPlugin)
        val scopeHash = sha256Hex(normalizeAccountScopeKey(accountScopeKey))
        val scopeDir = File(File(rootDir, pluginHash), scopeHash)
        val plan = planEviction({ it.key == ScopeCacheKey(pluginHash, scopeHash) }, { it == scopeDir }, resetArchived = false)
        var freed = executeEvictionPlan(plan)
        if (scopeDir !in plan.protectedDirs) { freed += deleteDirAndCount(scopeDir); pruneEmptyParentDir(scopeDir.parentFile) }
        telemetry.clearScope(normPlugin, scopeHash); return freed
    }

    fun clearPlugin(pluginId: String): Long {
        val normPlugin = normalizePluginId(pluginId); val pluginHash = sha256Hex(normPlugin)
        val pluginDir = File(rootDir, pluginHash)
        val plan = planEviction({ it.key.pluginHash == pluginHash }, { it.parentFile == pluginDir }, resetArchived = false)
        var freed = executeEvictionPlan(plan)
        if (plan.protectedDirs.isEmpty()) freed += deleteDirAndCount(pluginDir)
        else pluginDir.listFiles().orEmpty().filter { it !in plan.protectedDirs }.forEach { freed += deleteDirAndCount(it) }
        telemetry.clearPlugin(normPlugin); return freed
    }

    fun clearAll(): Long {
        val plan = planEviction({ true }, { true }, resetArchived = true)
        var freed = executeEvictionPlan(plan)
        if (plan.protectedDirs.isEmpty()) freed += deleteDirAndCount(rootDir) else {
            for (pluginDir in rootDir.listFiles().orEmpty()) {
                pluginDir.listFiles().orEmpty().filter { it !in plan.protectedDirs }.forEach { freed += deleteDirAndCount(it) }
                pruneEmptyParentDir(pluginDir)
            }
        }
        telemetry.clearAll(); return freed
    }

    fun trimOpenCaches(keepPluginId: String? = null) {
        val keepHash = keepPluginId?.trim()?.takeIf { it.isNotEmpty() }?.let(::sha256Hex)
        val toClose = synchronized(lock) {
            val out = ArrayList<ManagedScopeCache>()
            val iter = openCaches.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next().value
                if (entry.activeRefs > 0 || (keepHash != null && entry.key.pluginHash == keepHash)) continue
                iter.remove(); archiveStatsLocked(entry.cache); out.add(entry)
            }
            out
        }
        toClose.forEach { runCatching { it.cache.close() } }
    }

    override fun close() {
        val idleToClose = synchronized(lock) {
            val out = ArrayList<ManagedScopeCache>()
            val iter = openCaches.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next().value
                iter.remove()
                if (entry.activeRefs == 0) { archiveStatsLocked(entry.cache); out.add(entry) } else entry.pendingClose = true
            }
            out
        }
        idleToClose.forEach { runCatching { it.cache.close() } }
    }

    fun totalBytes(): Long = directorySizeBytes(rootDir)

    fun recordOutcome(pluginId: String, accountScopeKey: String?, outcome: PluginHttpCacheOutcome) {
        telemetry.record(normalizePluginId(pluginId), sha256Hex(normalizeAccountScopeKey(accountScopeKey)), outcome)
    }

    fun telemetrySnapshot(): PluginHttpCacheTelemetrySnapshot = telemetry.snapshot(
        openScopeCount = synchronized(lock) { openCaches.size },
        maxBytesPerScope = maxBytesPerScope, maxTotalBytes = maxTotalBytes, totalBytesUsed = totalBytes(),
        scopeBytesLookup = { pluginId, scopeHash -> directorySizeBytes(File(pluginDirectoryFor(pluginId), scopeHash)) },
    )

    fun stats(): PluginReadOnlyHttpCacheStats {
        val bytes = totalBytes()
        return synchronized(lock) {
            var hits = archivedHitCount; var network = archivedNetworkCount; var requests = archivedRequestCount
            for (entry in openCaches.values) { hits += entry.cache.hitCount(); network += entry.cache.networkCount(); requests += entry.cache.requestCount() }
            PluginReadOnlyHttpCacheStats(hits, network, requests, bytes, openCaches.size)
        }
    }

    private fun planEviction(
        predicate: (ManagedScopeCache) -> Boolean,
        includeDraining: (File) -> Boolean,
        resetArchived: Boolean,
    ): EvictionPlan {
        val idle = ArrayList<ManagedScopeCache>()
        val active = ArrayList<ManagedScopeCache>()
        val protectedDirs = HashSet<File>()
        synchronized(lock) {
            if (resetArchived) { archivedHitCount = 0; archivedNetworkCount = 0; archivedRequestCount = 0 }
            val iter = openCaches.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next().value
                if (!predicate(entry)) continue
                iter.remove()
                if (entry.activeRefs == 0) idle.add(entry) else {
                    entry.pendingClose = true; entry.deleteAfterClose = true
                    drainingDirs.add(entry.dir); protectedDirs.add(entry.dir); active.add(entry)
                }
            }
            drainingDirs.filterTo(protectedDirs, includeDraining)
        }
        return EvictionPlan(idle, active, protectedDirs)
    }

    private fun executeEvictionPlan(plan: EvictionPlan): Long {
        plan.idleToClose.forEach { runCatching { it.cache.close() } }
        return plan.activeToEvict.sumOf { entry ->
            val before = directorySizeBytes(entry.dir)
            runCatching { entry.cache.evictAll() }
            (before - directorySizeBytes(entry.dir)).coerceAtLeast(0L)
        }
    }

    private fun enforceGlobalDiskBudget(protectKey: ScopeCacheKey? = null) {
        if (!rootDir.isDirectory) return
        val scopeDirs = rootDir.listFiles().orEmpty().filter(File::isDirectory)
            .flatMap { it.listFiles().orEmpty().filter(File::isDirectory) }
        if (scopeDirs.isEmpty()) return
        var total = 0L
        val sized = scopeDirs.map { dir ->
            val size = directorySizeBytes(dir); total += size; Triple(dir, size, latestModifiedMs(dir))
        }
        if (total <= maxTotalBytes) return
        val targetBytes = (maxTotalBytes * 85L) / 100L
        for ((dir, size, _) in sized.sortedBy { it.third }) {
            if (total <= targetBytes) break
            val pluginHash = dir.parentFile?.name ?: continue
            val key = ScopeCacheKey(pluginHash, dir.name)
            if (key == protectKey) continue
            var closedEntry: ManagedScopeCache? = null
            val canDelete = synchronized(lock) {
                if (dir in drainingDirs) return@synchronized false
                val open = openCaches[key]
                if (open != null) {
                    if (open.activeRefs > 0) return@synchronized false
                    openCaches.remove(key); archiveStatsLocked(open.cache); closedEntry = open
                }
                true
            }
            if (!canDelete) continue
            closedEntry?.let { runCatching { it.cache.close() } }
            runCatching { dir.deleteRecursively() }
            pruneEmptyParentDir(dir.parentFile)
            total = (total - size).coerceAtLeast(0L)
        }
    }

    private fun evictOverflowOpenCachesLocked(keepKey: ScopeCacheKey): List<ManagedScopeCache> {
        val toClose = ArrayList<ManagedScopeCache>()
        val iter = openCaches.entries.iterator()
        while (openCaches.size > maxOpenCaches && iter.hasNext()) {
            val entry = iter.next().value
            if (entry.key == keepKey) continue
            iter.remove()
            if (entry.activeRefs == 0) { archiveStatsLocked(entry.cache); toClose.add(entry) } else entry.pendingClose = true
        }
        return toClose
    }

    private fun archiveStatsLocked(cache: Cache) {
        archivedHitCount += cache.hitCount(); archivedNetworkCount += cache.networkCount(); archivedRequestCount += cache.requestCount()
    }

    private fun deleteDirAndCount(dir: File): Long {
        val bytes = directorySizeBytes(dir)
        runCatching { dir.deleteRecursively() }
        return bytes
    }

    private fun pruneEmptyParentDir(parent: File?) {
        if (parent != null && parent != rootDir && parent.listFiles()?.isEmpty() == true) {
            runCatching { parent.delete() }
        }
    }

    internal fun isRequestEligible(
        normalizedMethod: String,
        url: HttpUrl,
        request: PluginHttpRequest,
        spec: TrafficExecutionSpec,
    ): Boolean = (normalizedMethod == "GET" || normalizedMethod == "HEAD") &&
        !hasCacheOptOutHeader(request.headers) &&
        isEndpointAndUrlEligible(url, request.endpointTag ?: spec.endpointTag)

    internal fun isHopEligible(
        okRequest: Request,
        url: HttpUrl,
        originalRequest: PluginHttpRequest,
        spec: TrafficExecutionSpec,
    ): Boolean {
        val method = okRequest.method.uppercase(Locale.ROOT)
        return (method == "GET" || method == "HEAD") &&
            !okRequest.cacheControl.noStore &&
            isEndpointAndUrlEligible(url, originalRequest.endpointTag ?: spec.endpointTag)
    }

    companion object {
        const val CACHE_ROOT_DIR_NAME: String = "plugin_http_cache"
        const val DEFAULT_MAX_BYTES_PER_SCOPE: Long = 24L * 1024L * 1024L
        const val DEFAULT_MAX_TOTAL_BYTES: Long = 128L * 1024L * 1024L
        const val DEFAULT_MAX_OPEN_CACHES: Int = 12
        const val MAX_CACHEABLE_RESPONSE_BYTES: Long = 2L * 1024L * 1024L
        const val DEFAULT_ANONYMOUS_SCOPE_KEY: String = "anon"
        private const val GLOBAL_BUDGET_CHECK_INTERVAL: Int = 16
        private const val HEADER_NO_CACHE_LOWER: String = "x-weilox-no-cache"
        private const val HEADER_CACHE_MODE_LOWER: String = "x-weilox-cache"

        private val BLOCKED_CONTENT_TYPE_PREFIXES = listOf("audio/", "video/")
        private val BLOCKED_EXACT_CONTENT_TYPES = setOf(
            "application/octet-stream", "binary/octet-stream", "application/vnd.apple.mpegurl",
            "application/x-mpegurl", "application/mpegurl", "application/dash+xml",
        )
        private val BLOCKED_MEDIA_EXTENSIONS = listOf(
            ".m3u8", ".m3u", ".mpd", ".m4s", ".m4a", ".mp4", ".mp3", ".ts", ".flac", ".aac",
            ".ogg", ".opus", ".wav", ".alac", ".webm", ".mkv", ".avi", ".mov",
        )
        private val BLOCKED_SECURITY_TOKENS = setOf(
            "auth", "oauth", "oauth2", "login", "logout", "signin", "signout", "signup", "register",
            "token", "tokens", "session", "sessions", "cookie", "cookies", "qr", "qrcode", "qrlogin",
            "captcha", "verify", "credential", "credentials", "password", "passwd", "sso", "openid",
            "authstatus", "license", "licence", "drm", "widevine", "fairplay", "playready", "clearkey",
            "keyserver", "ckc", "spc", "scrobble", "scrobbles", "playhistory", "playlog", "playcount",
            "playrecord", "nowplaying", "report", "reports", "reporting", "telemetry", "beacon",
            "heartbeat", "logplay", "recordplay", "mutate", "mutation", "mutations",
        )
        private val BLOCKED_PATH_ACTION_TOKENS = setOf(
            "create", "update", "delete", "remove", "destroy", "modify", "edit", "submit", "upload",
            "revoke", "star", "unstar", "unfav", "unlike", "unfollow", "unsubscribe", "setrating",
            "addsong", "removesong", "reorder", "rename", "stream", "download",
        )
        private val BLOCKED_COMBINED_SEGMENTS = setOf(
            "playhistory", "nowplaying", "playlog", "playcount", "playrecord", "authstatus",
            "qrlogin", "setrating", "addsong", "removesong", "createplaylist", "updateplaylist",
            "deleteplaylist", "getmediasource", "acquiredrmlicense", "getauthstatus", "likesong",
            "unlikesong", "savealbum", "removealbum", "addtoplaylist", "removefromplaylist",
            "reorderplaylist", "ratesong",
        )
        private val ALLOWED_PAGINATION_QUERY_PARAMS = setOf(
            "pagetoken", "nexttoken", "nextpagetoken", "prevpagetoken", "cursortoken", "continuationtoken",
        )
        private val ACTION_QUERY_PARAM_NAMES = setOf("action", "op", "cmd", "method", "operation")
        private val CAMEL_SPLIT_REGEX = Regex("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")
        private val NON_ALNUM_REGEX = Regex("[^a-zA-Z0-9]+")
        private val CACHEABLE_STATUS_CODES = setOf(200, 203, 204, 300, 301, 308, 404, 405, 410, 414, 501)

        internal val responseSafetyInterceptor: Interceptor = Interceptor { chain ->
            val response = chain.proceed(chain.request())
            if (isResponseDisallowedForCache(response)) {
                response.newBuilder().header("Cache-Control", "no-store").build()
            } else response
        }

        internal fun isInternalCacheDirectiveHeader(lowerHeaderName: String): Boolean =
            lowerHeaderName == HEADER_NO_CACHE_LOWER || lowerHeaderName == HEADER_CACHE_MODE_LOWER

        internal fun hasCacheOptOutHeader(headers: Map<String, String>): Boolean = headers.any { (rawKey, rawValue) ->
            val key = rawKey.trim().lowercase(Locale.ROOT)
            val value = rawValue.trim().lowercase(Locale.ROOT)
            when (key) {
                "cache-control" -> value.split(',').any { it.trim() == "no-store" }
                HEADER_NO_CACHE_LOWER -> value == "true" || value == "1" || value == "yes"
                HEADER_CACHE_MODE_LOWER -> value in setOf("bypass", "no-store", "off", "false")
                else -> false
            }
        }

        internal fun isEndpointAndUrlEligible(url: HttpUrl, endpointTag: String?): Boolean {
            if (!endpointTag.isNullOrBlank() && isBlockedIdentifier(endpointTag, includeActions = true)) return false
            val lowerPath = url.encodedPath.lowercase(Locale.ROOT)
            if (BLOCKED_MEDIA_EXTENSIONS.any(lowerPath::endsWith)) return false
            for (rawSegment in url.pathSegments) {
                val clean = rawSegment.trim()
                if (clean.isNotEmpty() && isBlockedIdentifier(stripCommonEndpointSuffix(clean), includeActions = true)) return false
            }
            for (i in 0 until url.querySize) {
                val name = url.queryParameterName(i).trim()
                if (name.isEmpty()) continue
                val compactName = NON_ALNUM_REGEX.replace(name, "").lowercase(Locale.ROOT)
                if (compactName in ALLOWED_PAGINATION_QUERY_PARAMS) continue
                if (isBlockedIdentifier(name, includeActions = false)) return false
                if (compactName in ACTION_QUERY_PARAM_NAMES) {
                    val value = url.queryParameterValue(i)?.trim().orEmpty()
                    if (value.isNotEmpty() && isBlockedIdentifier(value, includeActions = true)) return false
                }
            }
            return true
        }

        private fun isBlockedIdentifier(raw: String, includeActions: Boolean): Boolean {
            val compact = NON_ALNUM_REGEX.replace(raw, "").lowercase(Locale.ROOT)
            if (compact in BLOCKED_COMBINED_SEGMENTS || compact in BLOCKED_SECURITY_TOKENS) return true
            if (includeActions && compact in BLOCKED_PATH_ACTION_TOKENS) return true
            return CAMEL_SPLIT_REGEX.split(raw)
                .flatMap { NON_ALNUM_REGEX.split(it) }
                .any { token ->
                    val lower = token.lowercase(Locale.ROOT)
                    lower in BLOCKED_SECURITY_TOKENS || (includeActions && lower in BLOCKED_PATH_ACTION_TOKENS)
                }
        }

        private fun stripCommonEndpointSuffix(segment: String): String {
            val lower = segment.lowercase(Locale.ROOT)
            return when {
                lower.endsWith(".view") || lower.endsWith(".json") -> segment.dropLast(5)
                lower.endsWith(".php") -> segment.dropLast(4)
                lower.endsWith(".do") -> segment.dropLast(3)
                lower.endsWith(".action") -> segment.dropLast(7)
                else -> segment
            }
        }

        private fun isResponseDisallowedForCache(response: Response): Boolean {
            if (response.code == 206 || response.header("Content-Range") != null) return true
            if (response.headers("Set-Cookie").isNotEmpty()) return true
            val contentType = response.header("Content-Type")
                ?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (contentType.isNotEmpty() &&
                (BLOCKED_CONTENT_TYPE_PREFIXES.any(contentType::startsWith) || contentType in BLOCKED_EXACT_CONTENT_TYPES)
            ) return true
            val headerLength = response.header("Content-Length")?.trim()?.toLongOrNull()
            if (headerLength != null && headerLength > MAX_CACHEABLE_RESPONSE_BYTES) return true
            val bodyLength = response.body.contentLength()
            if (bodyLength > MAX_CACHEABLE_RESPONSE_BYTES) return true
            if (bodyLength < 0L && response.code in CACHEABLE_STATUS_CODES && !response.cacheControl.noStore) {
                val peeked = runCatching { response.peekBody(MAX_CACHEABLE_RESPONSE_BYTES + 1L).contentLength() }
                    .getOrDefault(-1L)
                if (peeked > MAX_CACHEABLE_RESPONSE_BYTES) return true
            }
            return false
        }

        internal fun normalizePluginId(pluginId: String): String = pluginId.trim().ifEmpty { "_default" }
        internal fun normalizeAccountScopeKey(accountScopeKey: String?): String =
            accountScopeKey?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_ANONYMOUS_SCOPE_KEY

        internal fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        private fun directorySizeBytes(dir: File): Long {
            if (!dir.exists()) return 0L
            if (dir.isFile) return dir.length().coerceAtLeast(0L)
            var sum = 0L
            val stack = ArrayDeque<File>().apply { add(dir) }
            while (stack.isNotEmpty()) {
                for (child in stack.removeLast().listFiles() ?: continue) {
                    if (child.isDirectory) stack.add(child) else if (child.isFile) sum += child.length().coerceAtLeast(0L)
                }
            }
            return sum
        }

        private fun latestModifiedMs(dir: File): Long =
            dir.listFiles()?.fold(dir.lastModified()) { acc, child -> maxOf(acc, child.lastModified()) } ?: dir.lastModified()
    }
}
