package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.ui.settings.SourceCacheUsageItem
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

internal fun mergeOtherCacheUsageByServer(
    coverByServer: Map<ServerId, Long>,
    dbOtherByServerKey: Map<String, Long>,
    snapshotByServer: Map<ServerId, Long>,
): Map<ServerId, Long> {
    val merged = LinkedHashMap<ServerId, Long>()
    fun addBytes(id: ServerId, delta: Long) {
        if (delta <= 0L) return
        merged[id] = (merged[id] ?: 0L) + delta
    }
    coverByServer.forEach { (id, bytes) -> addBytes(id, bytes) }
    dbOtherByServerKey.forEach { (rawId, bytes) ->
        val trimmed = rawId.trim()
        if (trimmed.isNotEmpty()) addBytes(ServerId(trimmed), bytes)
    }
    snapshotByServer.forEach { (id, bytes) -> addBytes(id, bytes) }
    return merged
}

internal fun buildSourceCacheUsageItems(
    bytesByServer: Map<ServerId, Long>,
    servers: List<ServerConfig>,
    plugins: List<InstalledPlugin>,
    activeServerId: ServerId?,
    unknownPluginName: (pluginId: String) -> String = { id -> "Plugin Source ($id)" },
    localFallbackName: String = "Local Music Library",
    serverName: (ServerConfig) -> String = { it.name },
): ImmutableList<SourceCacheUsageItem> {
    val nameByServerId = HashMap<ServerId, String>(servers.size + plugins.size)
    plugins.forEach { plugin ->
        if (plugin.name.isNotBlank()) nameByServerId[plugin.serverId] = plugin.name
    }
    servers.forEach { server ->
        val label = serverName(server)
        if (label.isNotBlank()) nameByServerId[server.id] = label
    }
    return bytesByServer.entries
        .asSequence()
        .filter { (_, bytes) -> bytes > 0L }
        .map { (serverId, bytes) ->
            val displayName = nameByServerId[serverId] ?: when {
                serverId.isPluginId -> unknownPluginName(serverId.pluginIdOrNull ?: serverId.value)
                serverId.isLocalFolderId -> localFallbackName
                else -> serverId.value
            }
            SourceCacheUsageItem(
                serverId = serverId,
                displayName = displayName,
                isActive = serverId == activeServerId,
                isPlugin = serverId.isPluginId,
                bytes = bytes,
            )
        }
        .sortedWith(
            compareByDescending<SourceCacheUsageItem> { it.bytes }
                .thenByDescending { it.isActive }
                .thenBy { it.displayName },
        )
        .toImmutableList()
}
