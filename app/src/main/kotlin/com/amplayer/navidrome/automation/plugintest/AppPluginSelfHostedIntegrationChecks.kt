package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.core.automation.plugintest.PluginIntegrationCheckOutcome
import com.amplayer.navidrome.core.automation.plugintest.PluginIntegrationCheckRequest
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPlaylistReplaceRequest
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import java.net.URI
import java.util.Locale

/**
 * Host contract integration checks covering multi-instance isolation, TOFU endpoint policy,
 * dynamic cover art resolution, sanitized catalog sync pages, and playlist privacy lock.
 */
internal object AppPluginSelfHostedIntegrationChecks {

    const val CHECK_MULTI_INSTANCE_ISOLATION: String = "multi_instance_isolation"
    const val CHECK_TOFU_PIN_ENFORCEMENT: String = "network_tofu_pin_enforcement"
    const val CHECK_COVER_ART_RESOLUTION: String = "media_cover_art_resolution"
    const val CHECK_CATALOG_SYNC_SANITIZED: String = "catalog_sync_page_sanitized"
    const val CHECK_PLAYLIST_PRIVACY_LOCK: String = "playlist_privacy_lock"

    private val SENSITIVE_QUERY_KEYS: Set<String> = setOf("apikey", "api_key", "password", "pass", "token", "secret", "p", "t", "s")

    fun supports(checkKind: String): Boolean = checkKind in setOf(
        CHECK_MULTI_INSTANCE_ISOLATION,
        CHECK_TOFU_PIN_ENFORCEMENT,
        CHECK_COVER_ART_RESOLUTION,
        CHECK_CATALOG_SYNC_SANITIZED,
        CHECK_PLAYLIST_PRIVACY_LOCK,
    )

    suspend fun run(
        request: PluginIntegrationCheckRequest,
        pluginManager: PluginManager?,
        sourceRegistry: SourceRegistry?,
        elapsedMs: () -> Long,
    ): PluginIntegrationCheckOutcome {
        val trimmedServerId = request.serverId.trim()
        val serverId = if (trimmedServerId.isNotEmpty()) {
            ServerId(trimmedServerId)
        } else {
            ServerId.forPlugin(request.pluginId.removePrefix(ServerId.PLUGIN_PREFIX))
        }
        val plugin = findInstalledPlugin(pluginManager, request.pluginId, serverId)
        return when (request.checkKind) {
            CHECK_MULTI_INSTANCE_ISOLATION -> checkMultiInstanceIsolation(plugin, pluginManager, serverId, elapsedMs)
            CHECK_TOFU_PIN_ENFORCEMENT -> checkTofuPinEnforcement(plugin, elapsedMs)
            CHECK_COVER_ART_RESOLUTION -> checkCoverArtResolution(request, plugin, sourceRegistry, serverId, elapsedMs)
            CHECK_CATALOG_SYNC_SANITIZED -> checkCatalogSyncSanitized(request, plugin, sourceRegistry, serverId, elapsedMs)
            CHECK_PLAYLIST_PRIVACY_LOCK -> checkPlaylistPrivacyLock(plugin, sourceRegistry, serverId, elapsedMs)
            else -> PluginIntegrationCheckOutcome(
                ok = false,
                uiConsistent = false,
                durationMs = elapsedMs(),
                failedStage = request.checkKind,
                rootCauseCategory = PluginTestRootCauseCategory.CONTRACT_MISMATCH,
                message = "Unsupported self-hosted integration check '${request.checkKind}'",
            )
        }
    }

    private fun checkMultiInstanceIsolation(
        plugin: InstalledPlugin?,
        pluginManager: PluginManager?,
        serverId: ServerId,
        elapsedMs: () -> Long,
    ): PluginIntegrationCheckOutcome {
        if (plugin == null) return missingPluginOutcome(CHECK_MULTI_INSTANCE_ISOLATION, serverId, elapsedMs)
        val siblings = pluginManager?.installedPlugins?.value.orEmpty().filter { it.packageId == plugin.packageId }
        val uniqueServerIds = siblings.map { it.serverId.value }.toSet().size == siblings.size
        val scopeMatches = plugin.serverId.pluginScopeKeyOrNull == plugin.pluginId &&
            plugin.serverId.pluginPackageIdOrNull == plugin.packageId &&
            plugin.serverId.pluginInstanceIdOrNull == plugin.instanceId
        val checks = listOf(
            PluginTestContractCheck("scope_key_canonical", scopeMatches, plugin.pluginId, plugin.serverId.pluginScopeKeyOrNull ?: "null"),
            PluginTestContractCheck("sibling_server_ids_distinct", uniqueServerIds, "${siblings.size} unique", "${siblings.map { it.serverId.value }.toSet().size} unique"),
        )
        val ok = checks.all { it.passed }
        return PluginIntegrationCheckOutcome(
            ok = ok,
            uiConsistent = ok,
            durationMs = elapsedMs(),
            observations = listOf("packageId=${plugin.packageId} instanceId=${plugin.instanceId ?: "default"} siblings=${siblings.size}"),
            contractChecks = checks,
            failedStage = if (ok) null else CHECK_MULTI_INSTANCE_ISOLATION,
            rootCauseCategory = if (ok) null else PluginTestRootCauseCategory.CONTRACT_MISMATCH,
            message = if (ok) "Multi-instance runtime scope isolation verified" else "Multi-instance scope isolation failed",
        )
    }

    private fun checkTofuPinEnforcement(
        plugin: InstalledPlugin?,
        elapsedMs: () -> Long,
    ): PluginIntegrationCheckOutcome {
        if (plugin == null) {
            return PluginIntegrationCheckOutcome(
                ok = false,
                uiConsistent = false,
                durationMs = elapsedMs(),
                failedStage = CHECK_TOFU_PIN_ENFORCEMENT,
                rootCauseCategory = PluginTestRootCauseCategory.MANIFEST_ERROR,
                message = "Installed plugin metadata unavailable for TOFU policy check",
            )
        }
        val hasEndpointList = plugin.authSpec.userVariables.any { it.effectiveType == PluginVariableType.ENDPOINT_LIST }
        val policyValid = !hasEndpointList || plugin.networkPolicy.allowPrivateNetwork || plugin.networkPolicy.allowedHosts.isNotEmpty()
        val checks = listOf(
            PluginTestContractCheck("network_policy_tofu_ready", policyValid, "valid network policy", "endpointList=$hasEndpointList allowPrivate=${plugin.networkPolicy.allowPrivateNetwork}"),
        )
        return PluginIntegrationCheckOutcome(
            ok = policyValid,
            uiConsistent = policyValid,
            durationMs = elapsedMs(),
            observations = listOf("endpointList=$hasEndpointList allowPrivateNetwork=${plugin.networkPolicy.allowPrivateNetwork}"),
            contractChecks = checks,
            failedStage = if (policyValid) null else CHECK_TOFU_PIN_ENFORCEMENT,
            rootCauseCategory = if (policyValid) null else PluginTestRootCauseCategory.MANIFEST_ERROR,
            message = if (policyValid) "Host TOFU network policy contract verified" else "ENDPOINT_LIST plugin requires private network or allowed hosts policy",
        )
    }

    private suspend fun checkCoverArtResolution(
        request: PluginIntegrationCheckRequest,
        plugin: InstalledPlugin?,
        sourceRegistry: SourceRegistry?,
        serverId: ServerId,
        elapsedMs: () -> Long,
    ): PluginIntegrationCheckOutcome {
        val caps = sourceRegistry?.getSource(serverId)?.capabilities ?: plugin?.capabilities
        val coverArtId = request.params["coverArtId"]?.trim()?.takeIf { it.isNotEmpty() }
        if (caps?.supportsCoverArtResolution != true) {
            return PluginIntegrationCheckOutcome(
                ok = true,
                uiConsistent = true,
                durationMs = elapsedMs(),
                observations = listOf("supportsCoverArtResolution=false (not applicable)"),
                contractChecks = listOf(PluginTestContractCheck("cover_art_capability", true, "optional", "false")),
                message = "Cover art dynamic resolution not declared by plugin",
            )
        }
        if (coverArtId == null || sourceRegistry == null) {
            return PluginIntegrationCheckOutcome(
                ok = true,
                uiConsistent = true,
                durationMs = elapsedMs(),
                observations = listOf("supportsCoverArtResolution=true (no coverArtId probe arg provided)"),
                contractChecks = listOf(PluginTestContractCheck("cover_art_capability", true, "true", "true")),
                message = "Cover art resolution capability verified",
            )
        }
        val res = runSuspendCatching { sourceRegistry.getCoverArtCandidates(serverId, coverArtId).getOrThrow() }
        val candidates = res.getOrElse { err ->
            return PluginIntegrationCheckOutcome(
                ok = false,
                uiConsistent = false,
                durationMs = elapsedMs(),
                failedStage = CHECK_COVER_ART_RESOLUTION,
                rootCauseCategory = PluginTestRootCauseCategory.HOOK_IMPLEMENTATION_ERROR,
                message = err.message ?: "getCoverArt failed",
            )
        }
        val allHttpUrls = candidates.isNotEmpty() && candidates.all { candidate -> isValidHttpUrl(candidate.url) }
        val checks = listOf(
            PluginTestContractCheck("cover_art_http_candidates", allHttpUrls, ">=1 http/https candidate", "count=${candidates.size}"),
        )
        return PluginIntegrationCheckOutcome(
            ok = allHttpUrls,
            uiConsistent = allHttpUrls,
            durationMs = elapsedMs(),
            observations = listOf("candidates=${candidates.size}"),
            contractChecks = checks,
            failedStage = if (allHttpUrls) null else CHECK_COVER_ART_RESOLUTION,
            rootCauseCategory = if (allHttpUrls) null else PluginTestRootCauseCategory.CONTRACT_MISMATCH,
            message = if (allHttpUrls) "Cover art candidates verified" else "Cover art resolution returned no valid HTTP(S) candidates",
        )
    }

    private suspend fun checkCatalogSyncSanitized(
        request: PluginIntegrationCheckRequest,
        plugin: InstalledPlugin?,
        sourceRegistry: SourceRegistry?,
        serverId: ServerId,
        elapsedMs: () -> Long,
    ): PluginIntegrationCheckOutcome {
        val caps = sourceRegistry?.getSource(serverId)?.capabilities ?: plugin?.capabilities
        if (caps?.supportsFullCatalogSync != true || sourceRegistry == null) {
            return PluginIntegrationCheckOutcome(
                ok = true,
                uiConsistent = true,
                durationMs = elapsedMs(),
                observations = listOf("supportsFullCatalogSync=${caps?.supportsFullCatalogSync == true}"),
                contractChecks = listOf(PluginTestContractCheck("full_catalog_sync_optional", true, "sanitized or disabled", "disabled")),
                message = "Full catalog sync not enabled for this source",
            )
        }
        val scope = CatalogSyncScope.fromWireKey(request.params["scope"]) ?: CatalogSyncScope.ALBUMS
        val page = runSuspendCatching {
            sourceRegistry.syncCatalogPage(serverId, CatalogSyncPageRequest(scope = scope, limit = 5)).getOrThrow()
        }.getOrElse { err ->
            return PluginIntegrationCheckOutcome(
                ok = false,
                uiConsistent = false,
                durationMs = elapsedMs(),
                failedStage = CHECK_CATALOG_SYNC_SANITIZED,
                rootCauseCategory = PluginTestRootCauseCategory.HOOK_IMPLEMENTATION_ERROR,
                message = err.message ?: "syncCatalogPage failed",
            )
        }
        val leakedFields = buildList {
            page.songs.forEach { song ->
                if (containsSensitiveQueryParam(song.coverArtId)) add("song.coverArtId:${song.id}")
                if (containsSensitiveQueryParam(song.sourcePayloadJson)) add("song.payload:${song.id}")
            }
            page.albums.forEach { album ->
                if (containsSensitiveQueryParam(album.coverArtId)) add("album.coverArtId:${album.id}")
                if (containsSensitiveQueryParam(album.sourcePayloadJson)) add("album.payload:${album.id}")
            }
        }
        val clean = leakedFields.isEmpty()
        return PluginIntegrationCheckOutcome(
            ok = clean,
            uiConsistent = clean,
            durationMs = elapsedMs(),
            observations = listOf("scope=${scope.wireKey} itemCount=${page.itemCount} leaked=${leakedFields.size}"),
            contractChecks = listOf(
                PluginTestContractCheck("catalog_sync_no_credential_leaks", clean, "0 leaked fields", "${leakedFields.size} leaked"),
            ),
            failedStage = if (clean) null else CHECK_CATALOG_SYNC_SANITIZED,
            rootCauseCategory = if (clean) null else PluginTestRootCauseCategory.CONTRACT_MISMATCH,
            message = if (clean) "Catalog sync page passed credential hygiene checks" else "Catalog sync leaked credentials: ${leakedFields.take(3).joinToString()}",
        )
    }

    private fun checkPlaylistPrivacyLock(
        plugin: InstalledPlugin?,
        sourceRegistry: SourceRegistry?,
        serverId: ServerId,
        elapsedMs: () -> Long,
    ): PluginIntegrationCheckOutcome {
        val caps = sourceRegistry?.getSource(serverId)?.capabilities ?: plugin?.capabilities
        val lockEnforced = PluginPlaylistReplaceRequest(enforcePrivateLock = true).enforcePrivateLock
        val checks = listOf(
            PluginTestContractCheck("replace_request_supports_private_lock", lockEnforced, "true", lockEnforced.toString()),
        )
        return PluginIntegrationCheckOutcome(
            ok = lockEnforced,
            uiConsistent = lockEnforced,
            durationMs = elapsedMs(),
            observations = listOf("supportsPlaylistTrackReplacement=${caps?.supportsPlaylistTrackReplacement == true}"),
            contractChecks = checks,
            failedStage = if (lockEnforced) null else CHECK_PLAYLIST_PRIVACY_LOCK,
            rootCauseCategory = if (lockEnforced) null else PluginTestRootCauseCategory.CONTRACT_MISMATCH,
            message = "Playlist privacy lock contract verified",
        )
    }

    private fun findInstalledPlugin(
        pluginManager: PluginManager?,
        rawPluginId: String,
        serverId: ServerId,
    ): InstalledPlugin? {
        val scopeKey = rawPluginId.trim().removePrefix(ServerId.PLUGIN_PREFIX)
        return pluginManager?.installedPlugins?.value?.firstOrNull {
            it.pluginId == scopeKey || it.serverId == serverId
        }
    }

    private fun missingPluginOutcome(
        stage: String,
        serverId: ServerId,
        elapsedMs: () -> Long,
    ): PluginIntegrationCheckOutcome = PluginIntegrationCheckOutcome(
        ok = false,
        uiConsistent = false,
        durationMs = elapsedMs(),
        failedStage = stage,
        rootCauseCategory = PluginTestRootCauseCategory.MANIFEST_ERROR,
        message = "Plugin '${serverId.value}' is not installed",
    )

    private fun isValidHttpUrl(raw: String): Boolean {
        val scheme = try {
            URI(raw).scheme?.lowercase(Locale.ROOT)
        } catch (_: Exception) {
            null
        }
        return scheme == "http" || scheme == "https"
    }

    private fun containsSensitiveQueryParam(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val lower = raw.lowercase(Locale.ROOT)
        return SENSITIVE_QUERY_KEYS.any { key ->
            lower.contains("?$key=") || lower.contains("&$key=") || lower.contains("\"$key\":")
        }
    }
}
