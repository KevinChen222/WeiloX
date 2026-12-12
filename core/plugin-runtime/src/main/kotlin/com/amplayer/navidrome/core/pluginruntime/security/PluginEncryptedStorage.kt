package com.amplayer.navidrome.core.pluginruntime.security

import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Per-plugin AES-256-GCM encrypted general KV store (`kv_storage.enc`) exposed to sandboxed
 * scripts as `env.storage.{get,set,remove,keys}()` and referenced by declarative `requestHeaders`
 * via `{storage:<key>}`.
 *
 * Uses per-plugin `ConcurrentHashMap` locks so concurrent plugins never contend on a global lock.
 *
 * Enforces hard per-plugin quotas:
 * - Total serialized UTF-8 size <= `256 KiB` ([MAX_TOTAL_BYTES])
 * - Per-key serialized UTF-8 size <= `64 KiB` ([MAX_VALUE_BYTES])
 * - Maximum keys <= `128` ([MAX_KEYS])
 */
class PluginEncryptedStorage(
    private val store: PluginEncryptedFileStore,
) {
    private val locks = ConcurrentHashMap<String, Any>()
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val cache = ConcurrentHashMap<String, Map<String, JsonElement>>()

    fun getAll(pluginId: String): Map<String, JsonElement> = synchronized(lockFor(pluginId)) {
        LinkedHashMap(loadLocked(pluginId))
    }

    fun getSnapshotJson(pluginId: String): String = synchronized(lockFor(pluginId)) {
        val current = loadLocked(pluginId)
        if (current.isEmpty()) return@synchronized "{}"
        json.encodeToString(JsonObject.serializer(), JsonObject(current))
    }

    fun getString(pluginId: String, key: String): String? = synchronized(lockFor(pluginId)) {
        val cleanedKey = key.trim()
        if (cleanedKey.isEmpty()) return@synchronized null
        val elem = loadLocked(pluginId)[cleanedKey] ?: return@synchronized null
        when (elem) {
            is JsonNull -> null
            is JsonPrimitive -> elem.contentOrNull
            else -> json.encodeToString(JsonElement.serializer(), elem)
        }
    }

    fun set(pluginId: String, key: String, value: JsonElement) = synchronized(lockFor(pluginId)) {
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

    fun remove(pluginId: String, key: String) = synchronized(lockFor(pluginId)) {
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

        synchronized(lockFor(pluginId)) {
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

    fun clear(pluginId: String) = synchronized(lockFor(pluginId)) {
        cache.remove(pluginId)
        store.deleteFile(pluginId, KV_STORAGE_FILE_NAME)
    }

    private fun loadLocked(pluginId: String): Map<String, JsonElement> {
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
        cache[pluginId] = LinkedHashMap(next)
        if (next.isEmpty()) {
            store.deleteFile(pluginId, KV_STORAGE_FILE_NAME)
        } else {
            store.writeEncryptedText(pluginId, KV_STORAGE_FILE_NAME, serialized)
        }
    }

    private fun lockFor(pluginId: String): Any =
        locks.computeIfAbsent(PluginEncryptedFileStore.sanitizeSegment(pluginId)) { Any() }

    companion object {
        const val KV_STORAGE_FILE_NAME: String = "kv_storage.enc"
        const val MAX_TOTAL_BYTES: Int = 256 * 1024
        const val MAX_VALUE_BYTES: Int = 64 * 1024
        const val MAX_KEYS: Int = 128
        const val MAX_KEY_LENGTH: Int = 256
    }
}
