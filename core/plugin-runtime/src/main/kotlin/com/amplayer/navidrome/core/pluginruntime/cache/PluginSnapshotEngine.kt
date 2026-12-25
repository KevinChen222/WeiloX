package com.amplayer.navidrome.core.pluginruntime.cache

import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.isCacheTimestampFresh
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

internal enum class SnapshotSlot(val fileName: String) {
    HOME_FEED("home_feed.json"),
    DAILY_RECOMMEND_SONGS("daily_recommend_songs.json"),
    USER_PLAYLISTS("user_playlists.json"),
    SAVED_ALBUMS("saved_albums.json"),
    FOLLOWED_ARTISTS("followed_artists.json"),
    LIKED_SONGS("liked_songs.json"),
    LIKED_SONG_IDS("liked_song_ids.json"),
    SUBSCRIBED_PODCASTS("subscribed_podcasts.json"),
    EPISODE_RESUME("episode_resume.json"),
    RECENT_COLLECTIONS("recent_collections.json"),
}

internal class SnapshotSlotDescriptor<Dto, Domain : Any>(
    val slot: SnapshotSlot,
    val serializer: KSerializer<Dto>,
    val ttlKind: CacheResourceKind?,
    val shouldSave: (Domain) -> Boolean = { true },
    val toDto: (Domain, (String?) -> String?) -> Dto,
    val toDomain: (String, Dto) -> Domain,
    val postCheckFreshness: ((CachedPluginSnapshot<Domain>) -> CachedPluginSnapshot<Domain>)? = null,
)

/**
 * Generic thread-safe `(pluginId, accountScopeKey, slot)` SWR disk + memory snapshot engine with
 * 4-scope LRU pruning, write-through slot invalidation, and `trimMemory(keepPluginId)` eviction.
 */
internal class PluginSnapshotEngine(
    private val rootDir: File,
    private val clockMs: () -> Long,
    private val sanitizePayload: (String?) -> String?,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val globalLock = ReentrantReadWriteLock()
    private val pluginLocks = ConcurrentHashMap<String, Any>()
    private val memorySlots = ConcurrentHashMap<MemorySlotKey, CachedEnvelope<Any>>()

    val inMemorySlotCount: Int
        get() = memorySlots.size

    fun <Dto, Domain : Any> load(
        pluginId: String,
        accountScopeKey: String,
        descriptor: SnapshotSlotDescriptor<Dto, Domain>,
        preset: CacheRefreshPreset,
    ): CachedPluginSnapshot<Domain>? {
        val safePluginId = sanitizeSegmentOrNull(pluginId) ?: return null
        val safeScope = sanitizeSegmentOrNull(accountScopeKey) ?: return null
        val key = MemorySlotKey(safePluginId, safeScope, descriptor.slot)

        @Suppress("UNCHECKED_CAST")
        val memHit = memorySlots[key] as? CachedEnvelope<Domain>
        if (memHit != null) {
            return finalizeSnapshot(
                descriptor = descriptor,
                value = memHit.value,
                savedAtEpochMs = memHit.savedAtEpochMs,
                safeScope = safeScope,
                preset = preset,
            )
        }

        return globalLock.read {
            synchronized(lockFor(safePluginId)) {
                @Suppress("UNCHECKED_CAST")
                val rechecked = memorySlots[key] as? CachedEnvelope<Domain>
                if (rechecked != null) {
                    return@synchronized finalizeSnapshot(
                        descriptor = descriptor,
                        value = rechecked.value,
                        savedAtEpochMs = rechecked.savedAtEpochMs,
                        safeScope = safeScope,
                        preset = preset,
                    )
                }
                val loaded = readFromDiskLocked(pluginId, safePluginId, safeScope, descriptor)
                    ?: return@synchronized null
                memorySlots[key] = CachedEnvelope(value = loaded.first, savedAtEpochMs = loaded.second)
                finalizeSnapshot(
                    descriptor = descriptor,
                    value = loaded.first,
                    savedAtEpochMs = loaded.second,
                    safeScope = safeScope,
                    preset = preset,
                )
            }
        }
    }

    fun <Dto, Domain : Any> save(
        pluginId: String,
        accountScopeKey: String,
        descriptor: SnapshotSlotDescriptor<Dto, Domain>,
        domainValue: Domain,
    ) {
        if (!descriptor.shouldSave(domainValue)) return
        val safePluginId = sanitizeSegmentOrNull(pluginId) ?: return
        val safeScope = sanitizeSegmentOrNull(accountScopeKey) ?: return
        globalLock.read {
            synchronized(lockFor(safePluginId)) {
                saveLocked(safePluginId, safeScope, descriptor, domainValue)
            }
        }
    }

    fun <Dto, Domain : Any> mutate(
        pluginId: String,
        accountScopeKey: String,
        descriptor: SnapshotSlotDescriptor<Dto, Domain>,
        defaultValue: Domain,
        strictSegments: Boolean = false,
        transform: (Domain) -> Pair<Domain, Boolean>,
    ): Domain {
        val safePluginId = if (strictSegments) sanitizeSegment(pluginId) else (sanitizeSegmentOrNull(pluginId) ?: return defaultValue)
        val safeScope = if (strictSegments) sanitizeSegment(accountScopeKey) else (sanitizeSegmentOrNull(accountScopeKey) ?: return defaultValue)
        return globalLock.read {
            synchronized(lockFor(safePluginId)) {
                val key = MemorySlotKey(safePluginId, safeScope, descriptor.slot)
                @Suppress("UNCHECKED_CAST")
                val current = (memorySlots[key] as? CachedEnvelope<Domain>)?.value
                    ?: readFromDiskLocked(pluginId, safePluginId, safeScope, descriptor)?.also { (domain, savedAt) ->
                        memorySlots[key] = CachedEnvelope(value = domain, savedAtEpochMs = savedAt)
                    }?.first
                    ?: defaultValue
                val (updated, shouldPersist) = transform(current)
                if (shouldPersist) {
                    saveLocked(safePluginId, safeScope, descriptor, updated)
                }
                updated
            }
        }
    }

    fun deleteSlot(
        pluginId: String,
        accountScopeKey: String,
        slot: SnapshotSlot,
    ) {
        val safePluginId = sanitizeSegmentOrNull(pluginId) ?: return
        val safeScope = sanitizeSegmentOrNull(accountScopeKey) ?: return
        globalLock.read {
            synchronized(lockFor(safePluginId)) {
                memorySlots.remove(MemorySlotKey(safePluginId, safeScope, slot))
                slotFile(safePluginId, safeScope, slot).delete()
            }
        }
    }

    fun clearSlotAcrossAllPlugins(slot: SnapshotSlot) {
        globalLock.write {
            for (key in memorySlots.keys.toList()) {
                if (key.slot == slot) {
                    memorySlots.remove(key)
                }
            }
            if (!rootDir.isDirectory) return@write
            rootDir.listFiles()?.forEach { pluginDir ->
                if (!pluginDir.isDirectory) return@forEach
                pluginDir.listFiles()?.forEach { scopeDir ->
                    if (!scopeDir.isDirectory) return@forEach
                    File(scopeDir, slot.fileName).delete()
                }
            }
        }
    }

    /**
     * Evicts in-memory snapshot slots while keeping disk files warm.
     * When [keepPluginId] is non-null, slots for that active plugin stay resident in memory.
     */
    fun trimMemory(keepPluginId: String? = null): Int {
        val safeKeep = keepPluginId?.let(::sanitizeSegmentOrNull)
        if (safeKeep == null) {
            val evicted = memorySlots.size
            memorySlots.clear()
            return evicted
        }
        var evicted = 0
        for (key in memorySlots.keys.toList()) {
            if (key.pluginId != safeKeep && memorySlots.remove(key) != null) {
                evicted++
            }
        }
        return evicted
    }

    fun getUsageByServer(): Map<ServerId, Long> = globalLock.read {
        if (!rootDir.isDirectory) return@read emptyMap()
        val result = LinkedHashMap<ServerId, Long>()
        val children = rootDir.listFiles().orEmpty().sortedBy { it.name }
        for (pluginDir in children) {
            if (!pluginDir.isDirectory) continue
            val pluginId = pluginDir.name.trim().takeIf { it.isNotEmpty() && ':' !in it } ?: continue
            val serverId = runCatching { ServerId.forPlugin(pluginId) }.getOrNull() ?: continue
            val bytes = synchronized(lockFor(pluginId)) { directoryBytes(pluginDir) }
            if (bytes > 0L) {
                result[serverId] = bytes
            }
        }
        result
    }

    fun clearAll(): Long = globalLock.write {
        val freed = if (rootDir.isDirectory) directoryBytes(rootDir) else 0L
        memorySlots.clear()
        rootDir.listFiles().orEmpty().forEach { it.deleteRecursively() }
        freed
    }

    fun clearPlugin(pluginId: String): Long {
        val safePluginId = sanitizeSegmentOrNull(pluginId) ?: return 0L
        return globalLock.read {
            synchronized(lockFor(safePluginId)) {
                memorySlots.keys.removeIf { it.pluginId == safePluginId }
                val dir = File(rootDir, safePluginId)
                if (!dir.exists()) return@synchronized 0L
                val freed = directoryBytes(dir)
                dir.deleteRecursively()
                freed
            }
        }
    }

    fun clearScope(pluginId: String, accountScopeKey: String): Long {
        val safePluginId = sanitizeSegmentOrNull(pluginId) ?: return 0L
        val safeScope = sanitizeSegmentOrNull(accountScopeKey) ?: return 0L
        return globalLock.read {
            synchronized(lockFor(safePluginId)) {
                memorySlots.keys.removeIf { it.pluginId == safePluginId && it.scopeKey == safeScope }
                val scopeDir = File(File(rootDir, safePluginId), safeScope)
                if (!scopeDir.exists()) return@synchronized 0L
                val freed = directoryBytes(scopeDir)
                scopeDir.deleteRecursively()
                freed
            }
        }
    }

    private fun <Dto, Domain : Any> readFromDiskLocked(
        pluginId: String,
        safePluginId: String,
        safeScope: String,
        descriptor: SnapshotSlotDescriptor<Dto, Domain>,
    ): Pair<Domain, Long>? {
        val file = slotFile(safePluginId, safeScope, descriptor.slot)
        if (!file.isFile) return null
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return null
        val envelopeSerializer = SnapshotEnvelopeDto.serializer(descriptor.serializer)
        val decoded = runCatching { json.decodeFromString(envelopeSerializer, raw) }.getOrNull()
            ?: return null
        if (decoded.schemaVersion != CURRENT_SCHEMA_VERSION) {
            file.delete()
            return null
        }
        val domain = runCatching { descriptor.toDomain(pluginId, decoded.payload) }.getOrNull() ?: return null
        return domain to decoded.savedAtEpochMs
    }

    private fun <Dto, Domain : Any> saveLocked(
        safePluginId: String,
        safeScope: String,
        descriptor: SnapshotSlotDescriptor<Dto, Domain>,
        domainValue: Domain,
    ) {
        val now = clockMs()
        val key = MemorySlotKey(safePluginId, safeScope, descriptor.slot)
        memorySlots[key] = CachedEnvelope(value = domainValue, savedAtEpochMs = now)

        val dto = descriptor.toDto(domainValue, sanitizePayload)
        val envelope = SnapshotEnvelopeDto(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            savedAtEpochMs = now,
            payload = dto,
        )
        val encoded = json.encodeToString(SnapshotEnvelopeDto.serializer(descriptor.serializer), envelope)
        val target = slotFile(safePluginId, safeScope, descriptor.slot)
        runCatching {
            atomicWriteText(target, encoded)
            pruneExcessScopesLocked(safePluginId, keepScope = safeScope)
        }
    }

    private fun <Dto, Domain : Any> finalizeSnapshot(
        descriptor: SnapshotSlotDescriptor<Dto, Domain>,
        value: Domain,
        savedAtEpochMs: Long,
        safeScope: String,
        preset: CacheRefreshPreset,
    ): CachedPluginSnapshot<Domain> {
        val base = CachedPluginSnapshot(
            value = value,
            savedAtEpochMs = savedAtEpochMs,
            isFresh = isFresh(savedAtEpochMs, descriptor.ttlKind, preset),
            accountScopeKey = safeScope,
        )
        return descriptor.postCheckFreshness?.invoke(base) ?: base
    }

    private fun isFresh(
        savedAtEpochMs: Long,
        ttlKind: CacheResourceKind?,
        preset: CacheRefreshPreset,
    ): Boolean {
        if (ttlKind == null) return true
        return isCacheTimestampFresh(
            validatedAtEpochMs = savedAtEpochMs,
            nowEpochMs = clockMs(),
            ttlMs = ttlKind.ttlMs(preset),
        )
    }

    private fun pruneExcessScopesLocked(safePluginId: String, keepScope: String) {
        val pluginDir = File(rootDir, safePluginId)
        val scopeDirs = pluginDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        if (scopeDirs.size <= MAX_SCOPES_PER_PLUGIN) return
        val victims = scopeDirs
            .filter { it.name != keepScope }
            .sortedBy { latestModifiedMs(it) }
            .take((scopeDirs.size - MAX_SCOPES_PER_PLUGIN).coerceAtLeast(0))
        for (victim in victims) {
            victim.deleteRecursively()
            memorySlots.keys.removeIf { it.pluginId == safePluginId && it.scopeKey == victim.name }
        }
    }

    private fun lockFor(safePluginId: String): Any =
        pluginLocks.computeIfAbsent(safePluginId) { Any() }

    private fun slotFile(safePluginId: String, safeScope: String, slot: SnapshotSlot): File =
        File(File(File(rootDir, safePluginId), safeScope), slot.fileName)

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

    private fun directoryBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.add(dir)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (child.isDirectory) {
                    stack.add(child)
                } else if (child.isFile && !child.name.contains(".tmp.")) {
                    total += child.length().coerceAtLeast(0L)
                }
            }
        }
        return total
    }

    fun countEntriesForPlugin(pluginId: String): Int {
        val safePluginId = sanitizeSegmentOrNull(pluginId) ?: return 0
        val keys = HashSet<String>()
        memorySlots.keys.forEach { key ->
            if (key.pluginId == safePluginId) keys.add("${key.scopeKey}/${key.slot.fileName}")
        }
        globalLock.read {
            val pluginDir = File(rootDir, safePluginId)
            if (pluginDir.isDirectory) {
                pluginDir.listFiles().orEmpty().filter { it.isDirectory }.forEach { scopeDir ->
                    scopeDir.listFiles().orEmpty().forEach { file ->
                        if (file.isFile && file.name.endsWith(".json") && !file.name.contains(".tmp.")) {
                            keys.add("${scopeDir.name}/${file.name}")
                        }
                    }
                }
            }
        }
        return keys.size
    }

    private fun latestModifiedMs(dir: File): Long {
        var latest = dir.lastModified()
        dir.listFiles()?.forEach { child ->
            val mod = child.lastModified()
            if (mod > latest) latest = mod
        }
        return latest
    }

    private data class MemorySlotKey(
        val pluginId: String,
        val scopeKey: String,
        val slot: SnapshotSlot,
    )

    private data class CachedEnvelope<T>(
        val value: T,
        val savedAtEpochMs: Long,
    )

    companion object {
        private const val CURRENT_SCHEMA_VERSION: Int = 1
        private const val MAX_SCOPES_PER_PLUGIN: Int = 4

        // Preserves a single non-edge '@' so multi-instance snapshot directories ("pkg@home")
        // round-trip bijectively via ServerId.forPlugin(dir.name) without colliding with "pkg_home".
        private val UNSAFE_SEGMENT_CHAR_REGEX = Regex("[^A-Za-z0-9._@-]")

        internal fun sanitizeSegment(raw: String): String {
            val cleaned = raw.trim().replace(UNSAFE_SEGMENT_CHAR_REGEX, "_")
            val firstAt = cleaned.indexOf('@')
            val validAt = firstAt < 0 || (
                firstAt > 0 &&
                    firstAt < cleaned.lastIndex &&
                    cleaned.indexOf('@', firstAt + 1) < 0
                )
            require(
                cleaned.isNotEmpty() &&
                    cleaned != "." &&
                    cleaned != ".." &&
                    !cleaned.contains("..") &&
                    validAt,
            ) {
                "Invalid snapshot cache segment"
            }
            return cleaned
        }

        internal fun sanitizeSegmentOrNull(raw: String): String? =
            runCatching { sanitizeSegment(raw) }.getOrNull()
    }
}
