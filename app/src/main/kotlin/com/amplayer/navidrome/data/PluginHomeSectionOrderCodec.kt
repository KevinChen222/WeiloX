package com.amplayer.navidrome.data

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Pure JVM codec and sanitizer for per-source plugin Home section ordering persisted in
 * `AppUiPreferences` and Backup v5 payloads.
 */
internal object PluginHomeSectionOrderCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun sanitizeOrder(rawOrder: Collection<String>): ImmutableList<String> {
        val seen = LinkedHashSet<String>(rawOrder.size)
        for (raw in rawOrder) {
            val cleaned = raw.trim()
            if (cleaned.isNotEmpty()) {
                seen.add(cleaned)
            }
        }
        return seen.toList().toImmutableList()
    }

    fun sanitizeMap(rawMap: Map<String, List<String>>): ImmutableMap<String, ImmutableList<String>> {
        if (rawMap.isEmpty()) return persistentMapOf()
        val result = LinkedHashMap<String, ImmutableList<String>>(rawMap.size)
        for ((rawKey, rawOrder) in rawMap) {
            val key = rawKey.trim()
            if (key.isEmpty()) continue
            val order = sanitizeOrder(rawOrder)
            if (order.isNotEmpty()) {
                result[key] = order
            }
        }
        return if (result.isEmpty()) persistentMapOf() else result.toImmutableMap()
    }

    fun decode(raw: String?): ImmutableMap<String, ImmutableList<String>> {
        if (raw.isNullOrBlank()) return persistentMapOf()
        return runCatching {
            sanitizeMap(json.decodeFromString<Map<String, List<String>>>(raw))
        }.getOrElse { persistentMapOf() }
    }

    fun encode(map: Map<String, List<String>>): String? {
        val clean = sanitizeMap(map)
        if (clean.isEmpty()) return null
        val wire = LinkedHashMap<String, List<String>>(clean.size)
        clean.forEach { (key, order) -> wire[key] = order.toList() }
        return json.encodeToString(wire)
    }
}
