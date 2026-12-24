package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.http.PluginRequestHeadersMatcher
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Pure helper functions for merging declarative stream request headers and resolving LX enhancer
 * quality catalogs on behalf of [ManagedPluginMusicSource].
 */
internal object ManagedPluginStreamSupport {

    fun mergeStreamRequestHeaders(
        stream: ResolvedStreamMedia,
        pluginId: String,
        rules: List<PluginRequestHeaderRule>,
        userVariables: Map<String, String>,
        encryptedStorage: PluginEncryptedStorage?,
    ): ResolvedStreamMedia {
        if (rules.isEmpty()) return stream
        val declarative = PluginRequestHeadersMatcher.resolveHeaders(
            url = stream.uri,
            kind = PluginRequestHeaderKind.AUDIO,
            rules = rules,
            userVariables = userVariables,
            storageLookup = { key -> encryptedStorage?.getString(pluginId, key) },
        )
        if (declarative.isEmpty()) return stream
        val merged = PluginRequestHeadersMatcher.mergeHeaders(
            defaults = declarative,
            overrides = stream.headers,
        )
        return stream.copy(headers = merged)
    }

    fun mergeEnhancedStreamRequestHeaders(
        stream: ResolvedStreamMedia,
        primaryPluginId: String,
        primaryRules: List<PluginRequestHeaderRule>,
        primaryUserVariables: Map<String, String>,
        enhancerPluginId: String,
        enhancerRules: List<PluginRequestHeaderRule>,
        authCoordinator: PluginAuthCoordinator,
        encryptedStorage: PluginEncryptedStorage?,
    ): ResolvedStreamMedia {
        if (primaryRules.isEmpty() && enhancerRules.isEmpty()) return stream
        val primaryDeclarative = if (primaryRules.isNotEmpty()) {
            PluginRequestHeadersMatcher.resolveHeaders(
                url = stream.uri,
                kind = PluginRequestHeaderKind.AUDIO,
                rules = primaryRules,
                userVariables = primaryUserVariables,
                storageLookup = { key -> encryptedStorage?.getString(primaryPluginId, key) },
            )
        } else {
            emptyMap()
        }
        val enhancerDeclarative = if (enhancerRules.isNotEmpty()) {
            PluginRequestHeadersMatcher.resolveHeaders(
                url = stream.uri,
                kind = PluginRequestHeaderKind.AUDIO,
                rules = enhancerRules,
                userVariables = authCoordinator.getUserVariables(enhancerPluginId),
                storageLookup = { key -> encryptedStorage?.getString(enhancerPluginId, key) },
            )
        } else {
            emptyMap()
        }
        val combinedDeclarative = PluginRequestHeadersMatcher.mergeHeaders(
            defaults = primaryDeclarative,
            overrides = enhancerDeclarative,
        )
        if (combinedDeclarative.isEmpty()) return stream
        val merged = PluginRequestHeadersMatcher.mergeHeaders(
            defaults = combinedDeclarative,
            overrides = stream.headers,
        )
        return stream.copy(headers = merged)
    }

    fun resolveEnhancerQualitiesForSong(
        enhancerInfo: PluginLxEnhancerInfo,
        song: Song,
        json: Json,
    ): List<AudioQualityTier> {
        if (enhancerInfo.supportedQualitiesBySource.isEmpty()) return emptyList()
        val payloadObj = song.sourcePayloadJson
            ?.takeIf { it.isNotBlank() }
            ?.let { raw -> runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() }
        val explicitHint = ((payloadObj?.get("lxSource") as? JsonPrimitive)?.contentOrNull
            ?: (payloadObj?.get("source") as? JsonPrimitive)?.contentOrNull)
            ?.trim()
            ?.lowercase(Locale.ROOT)
        val supported = enhancerInfo.supportedSourceKeys
        if (!explicitHint.isNullOrEmpty() && supported.isNotEmpty() && explicitHint !in supported) {
            return emptyList()
        }
        val sourceKey = if (!explicitHint.isNullOrEmpty() && (supported.isEmpty() || explicitHint in supported)) {
            explicitHint
        } else {
            supported.firstOrNull { it != "local" } ?: supported.firstOrNull() ?: "local"
        }
        return enhancerInfo.supportedQualitiesBySource[sourceKey].orEmpty()
    }
}
