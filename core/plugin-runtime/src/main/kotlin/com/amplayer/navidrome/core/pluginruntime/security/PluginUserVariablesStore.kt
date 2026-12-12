package com.amplayer.navidrome.core.pluginruntime.security

import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Per-plugin encrypted key-value store for MusicFree `userVariables` exposed via
 * `env.getUserVariables()`, using fine-grained per-plugin locks so one plugin's disk/cipher I/O
 * never blocks another plugin.
 */
class PluginUserVariablesStore(
    private val store: PluginEncryptedFileStore,
) {
    private val locks = ConcurrentHashMap<String, Any>()
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = ConcurrentHashMap<String, Map<String, String>>()

    fun getVariables(pluginId: String): Map<String, String> = synchronized(lockFor(pluginId)) {
        LinkedHashMap(loadLocked(pluginId))
    }

    fun saveVariables(pluginId: String, values: Map<String, String>) = synchronized(lockFor(pluginId)) {
        val cleaned = LinkedHashMap<String, String>()
        for ((k, v) in values) {
            val key = k.trim()
            if (key.isNotEmpty()) {
                cleaned[key] = v
            }
        }
        cache[pluginId] = LinkedHashMap(cleaned)
        store.writeEncryptedText(pluginId, USER_VARS_FILE_NAME, json.encodeToString(cleaned))
    }

    fun mergeVariables(pluginId: String, updates: Map<String, String>): Map<String, String> =
        synchronized(lockFor(pluginId)) {
            val merged = LinkedHashMap(loadLocked(pluginId))
            for ((k, v) in updates) {
                val key = k.trim()
                if (key.isEmpty()) continue
                if (v.isEmpty()) {
                    merged.remove(key)
                } else {
                    merged[key] = v
                }
            }
            cache[pluginId] = LinkedHashMap(merged)
            store.writeEncryptedText(pluginId, USER_VARS_FILE_NAME, json.encodeToString(merged))
            LinkedHashMap(merged)
        }

    fun removeKeys(pluginId: String, keys: Collection<String>) = synchronized(lockFor(pluginId)) {
        val current = LinkedHashMap(loadLocked(pluginId))
        var changed = false
        for (key in keys) {
            if (current.remove(key) != null) changed = true
        }
        if (changed) {
            cache[pluginId] = LinkedHashMap(current)
            store.writeEncryptedText(pluginId, USER_VARS_FILE_NAME, json.encodeToString(current))
        }
    }

    fun clearVariables(pluginId: String) = synchronized(lockFor(pluginId)) {
        cache.remove(pluginId)
        store.deleteFile(pluginId, USER_VARS_FILE_NAME)
    }

    private fun loadLocked(pluginId: String): Map<String, String> {
        cache[pluginId]?.let { return it }
        val raw = store.readDecryptedText(pluginId, USER_VARS_FILE_NAME)
        val decoded = if (raw != null) {
            runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }
        val copy = LinkedHashMap(decoded)
        cache[pluginId] = copy
        return copy
    }

    private fun lockFor(pluginId: String): Any =
        locks.computeIfAbsent(PluginEncryptedFileStore.sanitizeSegment(pluginId)) { Any() }

    private companion object {
        const val USER_VARS_FILE_NAME = "user_variables.enc"
    }
}
