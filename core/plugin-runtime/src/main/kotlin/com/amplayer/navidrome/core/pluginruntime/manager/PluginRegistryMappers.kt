package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrAuthSpec
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.core.source.PluginWebAuthSpec
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet

internal data class InstalledPackageRecord(
    val packageId: String,
    val name: String,
    val author: String? = null,
    val version: String? = null,
    val description: String? = null,
    val srcUrl: String? = null,
    val kind: PluginKind = PluginKind.PRIMARY,
    val supportsMultiInstance: Boolean = false,
    val packageFormat: PluginPackageFormat = PluginPackageFormat.SINGLE_JS,
    val iconFilePath: String? = null,
    val packageFileCount: Int = 1,
    val contentSha256: String? = null,
    val minHostVersion: String? = null,
    val availableUpdateVersion: String? = null,
    val lastUpdateCheckMs: Long = 0L,
    val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
    val authSpec: PluginAuthSpec = PluginAuthSpec(),
    val networkPolicy: PluginNetworkPolicy = PluginNetworkPolicy.UNRESTRICTED,
    val requestPolicy: PluginRequestPolicy = PluginRequestPolicy.DEFAULT,
    val scrobblePolicy: PluginScrobblePolicy = PluginScrobblePolicy.DEFAULT,
    val defaultAudioByteCachePolicy: StreamCachePolicy = StreamCachePolicy.ALLOW,
    val defaultUrlCachePolicy: StreamCachePolicy = StreamCachePolicy.NO_STORE,
    val requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
    val supportedSearchTypes: ImmutableSet<PluginSearchType> = persistentSetOf(),
    val declaredDomains: ImmutableList<String> = persistentListOf(),
    val librarySections: ImmutableList<PluginLibrarySectionSpec> = persistentListOf(),
    val hiddenLibraryCategories: ImmutableList<String> = persistentListOf(),
    val customSearchTabs: ImmutableList<PluginCustomSearchTab> = persistentListOf(),
    val lxEnhancerInfo: PluginLxEnhancerInfo? = null,
    val installedAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
) {
    fun toPublicPackage(instanceScopeKeys: List<String>): InstalledPluginPackage = InstalledPluginPackage(
        packageId = packageId,
        name = name,
        author = author,
        version = version,
        description = description,
        srcUrl = srcUrl,
        kind = kind,
        supportsMultiInstance = supportsMultiInstance,
        packageFormat = packageFormat,
        iconFilePath = iconFilePath,
        packageFileCount = packageFileCount,
        contentSha256 = contentSha256,
        minHostVersion = minHostVersion,
        availableUpdateVersion = availableUpdateVersion,
        capabilities = capabilities,
        authSpec = authSpec,
        networkPolicy = networkPolicy,
        requestPolicy = requestPolicy,
        scrobblePolicy = scrobblePolicy,
        instanceScopeKeys = instanceScopeKeys.toImmutableList(),
        installedAtEpochMs = installedAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
    )

    fun createInstanceRecord(
        scopeKey: String,
        serverId: ServerId,
        instanceId: String?,
        displayName: String,
        authState: PluginAuthState = PluginAuthState(),
        enabled: Boolean = true,
        attachedEnhancerId: String? = null,
        installedAt: Long = updatedAtEpochMs,
        updatedAt: Long = updatedAtEpochMs,
    ): InstalledPlugin = InstalledPlugin(
        pluginId = scopeKey, serverId = serverId, name = displayName, author = author, version = version,
        description = description, srcUrl = srcUrl, kind = kind, enabled = enabled, capabilities = capabilities,
        supportedSearchTypes = supportedSearchTypes, declaredDomains = declaredDomains, authSpec = authSpec,
        authState = authState, attachedEnhancerId = attachedEnhancerId,
        lxEnhancerInfo = lxEnhancerInfo?.copy(pluginId = scopeKey, enabled = enabled),
        installedAtEpochMs = installedAt, updatedAtEpochMs = updatedAt, requestPolicy = requestPolicy,
        scrobblePolicy = scrobblePolicy,
        defaultAudioByteCachePolicy = defaultAudioByteCachePolicy, defaultUrlCachePolicy = defaultUrlCachePolicy,
        networkPolicy = networkPolicy, requestHeaders = requestHeaders, minHostVersion = minHostVersion,
        availableUpdateVersion = availableUpdateVersion, lastUpdateCheckMs = lastUpdateCheckMs,
        packageFormat = packageFormat, iconFilePath = iconFilePath, packageFileCount = packageFileCount,
        librarySections = librarySections, hiddenLibraryCategories = hiddenLibraryCategories,
        customSearchTabs = customSearchTabs, contentSha256 = contentSha256,
        packageId = packageId, instanceId = instanceId, supportsMultiInstance = supportsMultiInstance,
    )

    fun applyUpgradeToInstance(existing: InstalledPlugin, nowMs: Long): InstalledPlugin {
        val preservedName = if (existing.instanceId != null) existing.name else name
        val preservedLxEnabled = existing.lxEnhancerInfo?.enabled ?: existing.enabled
        return existing.copy(
            name = preservedName, author = author, version = version, description = description, srcUrl = srcUrl,
            kind = kind, capabilities = capabilities, supportedSearchTypes = supportedSearchTypes,
            declaredDomains = declaredDomains, authSpec = authSpec, requestPolicy = requestPolicy,
            scrobblePolicy = scrobblePolicy,
            defaultAudioByteCachePolicy = defaultAudioByteCachePolicy, defaultUrlCachePolicy = defaultUrlCachePolicy,
            networkPolicy = networkPolicy, requestHeaders = requestHeaders, minHostVersion = minHostVersion,
            availableUpdateVersion = availableUpdateVersion, lastUpdateCheckMs = lastUpdateCheckMs,
            lxEnhancerInfo = lxEnhancerInfo?.copy(pluginId = existing.pluginId, enabled = preservedLxEnabled),
            updatedAtEpochMs = nowMs, packageFormat = packageFormat, iconFilePath = iconFilePath,
            packageFileCount = packageFileCount, librarySections = librarySections,
            hiddenLibraryCategories = hiddenLibraryCategories, customSearchTabs = customSearchTabs,
            contentSha256 = contentSha256, packageId = packageId, supportsMultiInstance = supportsMultiInstance,
        )
    }

    fun toDto(
        httpMeta: PluginUpdateHttpMeta? = null,
        entryModulePath: String? = null,
        iconFileName: String? = null,
        contentSha256: String? = this.contentSha256,
        activeRevision: String? = null,
    ): PersistedPluginPackageDto = PersistedPluginPackageDto(
        packageId = packageId, name = name, author = author, version = version, description = description,
        srcUrl = srcUrl, kind = kind, supportsMultiInstance = supportsMultiInstance,
        packageFormat = packageFormat, activeRevision = activeRevision, entryModulePath = entryModulePath,
        contentSha256 = contentSha256, iconFileName = iconFileName, packageFileCount = packageFileCount,
        minHostVersion = minHostVersion, capabilities = capabilities, authSpec = authSpec.toPersistedDto(),
        networkPolicy = networkPolicy.normalized(), requestPolicy = requestPolicy.normalized(),
        scrobblePolicy = scrobblePolicy.normalized(),
        defaultAudioByteCachePolicy = defaultAudioByteCachePolicy.name,
        defaultUrlCachePolicy = defaultUrlCachePolicy.name, requestHeaders = requestHeaders,
        supportedSearchTypes = supportedSearchTypes.map { it.name }, declaredDomains = declaredDomains.toList(),
        librarySections = librarySections.toList(), hiddenLibraryCategories = hiddenLibraryCategories.toList(),
        customSearchTabs = customSearchTabs.toList(), lxInfo = lxEnhancerInfo?.toPersistedDto(),
        etag = httpMeta?.etag, lastModified = httpMeta?.lastModified,
        availableUpdateVersion = availableUpdateVersion, lastUpdateCheckMs = lastUpdateCheckMs,
        installedAtEpochMs = installedAtEpochMs, updatedAtEpochMs = updatedAtEpochMs,
    )
}

internal fun InstalledPlugin.toDto(
    httpMeta: PluginUpdateHttpMeta? = null,
    entryModulePath: String? = null,
    iconFileName: String? = null,
    contentSha256: String? = null,
    activeRevision: String? = null,
): PersistedPluginRecordDto = PersistedPluginRecordDto(
    pluginId = pluginId, name = name, author = author, version = version, description = description,
    srcUrl = srcUrl, kind = kind, enabled = enabled, capabilities = capabilities,
    supportedSearchTypes = supportedSearchTypes.map { it.name }, declaredDomains = declaredDomains.toList(),
    authSpec = authSpec.toPersistedDto(), requestPolicy = requestPolicy.normalized(),
    scrobblePolicy = scrobblePolicy.normalized(),
    defaultAudioByteCachePolicy = defaultAudioByteCachePolicy.name,
    defaultUrlCachePolicy = defaultUrlCachePolicy.name, networkPolicy = networkPolicy.normalized(),
    requestHeaders = requestHeaders, minHostVersion = minHostVersion, etag = httpMeta?.etag,
    lastModified = httpMeta?.lastModified, lastUpdateCheckMs = lastUpdateCheckMs,
    availableUpdateVersion = availableUpdateVersion, attachedEnhancerId = attachedEnhancerId,
    lxInfo = lxEnhancerInfo?.toPersistedDto(), installedAtEpochMs = installedAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs, packageFormat = packageFormat, entryModulePath = entryModulePath,
    iconFileName = iconFileName, packageFileCount = packageFileCount, contentSha256 = contentSha256,
    activeRevision = activeRevision, librarySections = librarySections.toList(),
    hiddenLibraryCategories = hiddenLibraryCategories.toList(), customSearchTabs = customSearchTabs.toList(),
    packageId = packageId, instanceId = instanceId, instanceName = name.takeIf { instanceId != null },
    supportsMultiInstance = supportsMultiInstance,
)

internal fun PersistedPluginRecordDto.synthesizePackageDto(): PersistedPluginPackageDto {
    val pkgId = resolvedPackageId()
    val hasInstance = instanceId != null || ServerId.INSTANCE_SEPARATOR in pluginId
    return PersistedPluginPackageDto(
        packageId = pkgId, name = name, author = author, version = version, description = description,
        srcUrl = srcUrl, kind = kind, supportsMultiInstance = supportsMultiInstance || hasInstance,
        packageFormat = packageFormat, activeRevision = activeRevision, entryModulePath = entryModulePath,
        contentSha256 = contentSha256, iconFileName = iconFileName, packageFileCount = packageFileCount,
        minHostVersion = minHostVersion, capabilities = capabilities, authSpec = authSpec,
        networkPolicy = networkPolicy, requestPolicy = requestPolicy, scrobblePolicy = scrobblePolicy,
        defaultAudioByteCachePolicy = defaultAudioByteCachePolicy, defaultUrlCachePolicy = defaultUrlCachePolicy,
        requestHeaders = requestHeaders, supportedSearchTypes = supportedSearchTypes,
        declaredDomains = declaredDomains, librarySections = librarySections,
        hiddenLibraryCategories = hiddenLibraryCategories, customSearchTabs = customSearchTabs,
        lxInfo = lxInfo, etag = etag, lastModified = lastModified,
        availableUpdateVersion = availableUpdateVersion, lastUpdateCheckMs = lastUpdateCheckMs,
        installedAtEpochMs = installedAtEpochMs, updatedAtEpochMs = updatedAtEpochMs,
    )
}

internal fun PersistedPluginPackageDto.toDomain(
    resolvedIconFilePath: String? = null,
    resolvedPackageFileCount: Int = packageFileCount.coerceAtLeast(1),
    resolvedContentSha256: String? = contentSha256,
): InstalledPackageRecord {
    val normalizedPolicy = requestPolicy.normalized()
    val domainCaps = if (kind == PluginKind.PRIMARY) normalizedPolicy.applyTo(capabilities) else capabilities
    val domainLxInfo = if (kind == PluginKind.LX_ENHANCER) {
        lxInfo.toDomainLxInfo(packageId, name, version, author, description, srcUrl, enabled = true)
    } else {
        null
    }
    return InstalledPackageRecord(
        packageId = packageId, name = name, author = author, version = version, description = description,
        srcUrl = srcUrl, kind = kind, supportsMultiInstance = supportsMultiInstance,
        packageFormat = packageFormat, iconFilePath = resolvedIconFilePath,
        packageFileCount = resolvedPackageFileCount, contentSha256 = resolvedContentSha256,
        minHostVersion = minHostVersion, availableUpdateVersion = availableUpdateVersion,
        lastUpdateCheckMs = lastUpdateCheckMs, capabilities = domainCaps, authSpec = authSpec.toDomain(),
        networkPolicy = networkPolicy.normalized(), requestPolicy = normalizedPolicy,
        scrobblePolicy = scrobblePolicy.normalized(),
        defaultAudioByteCachePolicy = StreamCachePolicy.fromWireKey(defaultAudioByteCachePolicy) ?: StreamCachePolicy.ALLOW,
        defaultUrlCachePolicy = StreamCachePolicy.fromWireKey(defaultUrlCachePolicy) ?: StreamCachePolicy.NO_STORE,
        requestHeaders = requestHeaders,
        supportedSearchTypes = supportedSearchTypes.mapNotNull { runCatching { PluginSearchType.valueOf(it) }.getOrNull() }.toImmutableSet(),
        declaredDomains = declaredDomains.toImmutableList(), librarySections = librarySections.toImmutableList(),
        hiddenLibraryCategories = hiddenLibraryCategories.toImmutableList(),
        customSearchTabs = customSearchTabs.toImmutableList(), lxEnhancerInfo = domainLxInfo,
        installedAtEpochMs = installedAtEpochMs, updatedAtEpochMs = updatedAtEpochMs,
    )
}

internal fun PersistedPluginRecordDto.toDomain(
    authState: PluginAuthState,
    resolvedIconFilePath: String? = null,
    resolvedPackageFileCount: Int = packageFileCount.coerceAtLeast(1),
    resolvedContentSha256: String? = contentSha256,
    packageRecord: InstalledPackageRecord? = null,
): InstalledPlugin {
    val pkgId = resolvedPackageId()
    val resolvedInstanceId = instanceId?.trim()?.takeIf { it.isNotEmpty() }
        ?: pluginId.substringAfter(ServerId.INSTANCE_SEPARATOR, "").takeIf { it.isNotEmpty() }
    val normalizedPolicy = requestPolicy.normalized()
    val domainCaps = if (kind == PluginKind.PRIMARY) normalizedPolicy.applyTo(capabilities) else capabilities
    val domainLxInfo = if (kind == PluginKind.LX_ENHANCER) {
        lxInfo.toDomainLxInfo(pluginId, name, version, author, description, srcUrl, enabled = enabled)
    } else {
        null
    }
    val effectiveName = instanceName?.trim()?.takeIf { it.isNotEmpty() } ?: name
    return InstalledPlugin(
        pluginId = pluginId, serverId = ServerId.forPlugin(pluginId), name = effectiveName,
        author = author, version = version, description = description, srcUrl = srcUrl,
        kind = kind, enabled = enabled, capabilities = domainCaps,
        supportedSearchTypes = supportedSearchTypes.mapNotNull { runCatching { PluginSearchType.valueOf(it) }.getOrNull() }.toImmutableSet(),
        declaredDomains = declaredDomains.toImmutableList(), authSpec = authSpec.toDomain(),
        authState = authState, requestPolicy = normalizedPolicy,
        scrobblePolicy = scrobblePolicy.normalized(),
        defaultAudioByteCachePolicy = StreamCachePolicy.fromWireKey(defaultAudioByteCachePolicy) ?: StreamCachePolicy.ALLOW,
        defaultUrlCachePolicy = StreamCachePolicy.fromWireKey(defaultUrlCachePolicy) ?: StreamCachePolicy.NO_STORE,
        networkPolicy = networkPolicy.normalized(), requestHeaders = requestHeaders,
        minHostVersion = minHostVersion, availableUpdateVersion = availableUpdateVersion,
        lastUpdateCheckMs = lastUpdateCheckMs, attachedEnhancerId = attachedEnhancerId,
        lxEnhancerInfo = domainLxInfo, installedAtEpochMs = installedAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs, packageFormat = packageFormat,
        iconFilePath = resolvedIconFilePath, packageFileCount = resolvedPackageFileCount,
        librarySections = librarySections.toImmutableList(),
        hiddenLibraryCategories = hiddenLibraryCategories.toImmutableList(),
        customSearchTabs = customSearchTabs.toImmutableList(), contentSha256 = resolvedContentSha256,
        packageId = pkgId, instanceId = resolvedInstanceId,
        supportsMultiInstance = supportsMultiInstance || packageRecord?.supportsMultiInstance == true || resolvedInstanceId != null,
    )
}

internal fun buildPackageRecordFromPreview(
    preview: PluginPreviewInfo,
    staged: StagedPluginRevision,
    existingPkg: InstalledPackageRecord?,
    resolvedSrcUrl: String?,
    nowMs: Long,
): InstalledPackageRecord {
    val packageId = preview.pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR)
    val normalizedPolicy = preview.requestPolicy.normalized()
    val normalizedNetworkPolicy = preview.networkPolicy.normalized()
    val effectiveCapabilities = if (preview.kind == PluginKind.PRIMARY) normalizedPolicy.applyTo(preview.capabilities) else preview.capabilities
    return InstalledPackageRecord(
        packageId = packageId, name = preview.name, author = preview.author, version = preview.version,
        description = preview.description, srcUrl = resolvedSrcUrl, kind = preview.kind,
        supportsMultiInstance = preview.supportsMultiInstance || existingPkg?.supportsMultiInstance == true,
        packageFormat = preview.packageFormat, iconFilePath = staged.iconFilePath,
        packageFileCount = staged.effectiveFileCount, contentSha256 = staged.contentSha256,
        minHostVersion = preview.minHostVersion, availableUpdateVersion = null,
        lastUpdateCheckMs = if (existingPkg != null && resolvedSrcUrl != null) nowMs else (existingPkg?.lastUpdateCheckMs ?: 0L),
        capabilities = effectiveCapabilities, authSpec = preview.authSpec,
        networkPolicy = normalizedNetworkPolicy, requestPolicy = normalizedPolicy,
        scrobblePolicy = preview.scrobblePolicy.normalized(),
        defaultAudioByteCachePolicy = preview.defaultAudioByteCachePolicy,
        defaultUrlCachePolicy = staged.resolvedUrlCachePolicy, requestHeaders = preview.requestHeaders,
        supportedSearchTypes = preview.supportedSearchTypes, declaredDomains = preview.declaredDomains,
        librarySections = preview.librarySections, hiddenLibraryCategories = preview.hiddenLibraryCategories,
        customSearchTabs = preview.customSearchTabs, lxEnhancerInfo = preview.lxEnhancerInfo,
        installedAtEpochMs = existingPkg?.installedAtEpochMs ?: nowMs, updatedAtEpochMs = nowMs,
    )
}

private fun PluginAuthSpec.toPersistedDto(): PersistedAuthSpecDto = PersistedAuthSpecDto(
    userVariables = userVariables.map {
        PersistedUserVarDto(
            key = it.key,
            name = it.name,
            hint = it.hint,
            secret = it.secret,
            type = it.type.wireKey,
            options = it.options,
            helpUrl = it.safeHelpUrl,
            endpointListSpec = it.endpointListSpec,
        )
    },
    webAuth = webAuth?.let {
        PersistedWebAuthDto(
            loginUrl = it.loginUrl, userAgent = it.userAgent, cookieDomains = it.cookieDomains.toList(),
            requiredCookies = it.requiredCookies.toList(), captureCookies = it.captureCookies.toList(),
            targetCookieVariable = it.targetCookieVariable, hint = it.hint,
            successUrlPatterns = it.successUrlPatterns.toList(), autoCapture = it.autoCapture,
        )
    },
    qrAuth = qrAuth?.let { PersistedQrAuthDto(it.pollIntervalMs, it.hint) },
    supportsAuthStatus = supportsAuthStatus,
    supportsLogout = supportsLogout,
)

private fun PersistedAuthSpecDto.toDomain(): PluginAuthSpec = PluginAuthSpec(
    userVariables = userVariables.map {
        val parsedType = PluginVariableType.fromWireKey(it.type)
        val effectiveSecret = it.secret || parsedType == PluginVariableType.PASSWORD
        val resolvedType = when {
            effectiveSecret -> PluginVariableType.PASSWORD
            parsedType != null -> parsedType
            else -> PluginVariableType.TEXT
        }
        PluginUserVariableSpec(
            key = it.key, name = it.name, hint = it.hint, secret = effectiveSecret, type = resolvedType,
            options = it.options,
            helpUrl = it.helpUrl?.trim()?.takeIf { url ->
                url.startsWith("https://", ignoreCase = true) && url.length > "https://".length
            },
            endpointListSpec = it.endpointListSpec,
        )
    }.toImmutableList(),
    webAuth = webAuth?.let {
        PluginWebAuthSpec(
            loginUrl = it.loginUrl, userAgent = it.userAgent, cookieDomains = it.cookieDomains.toImmutableList(),
            requiredCookies = it.requiredCookies.toImmutableList(), captureCookies = it.captureCookies.toImmutableList(),
            targetCookieVariable = it.targetCookieVariable, hint = it.hint,
            successUrlPatterns = it.successUrlPatterns.toImmutableList(), autoCapture = it.autoCapture,
        )
    },
    qrAuth = qrAuth?.let {
        PluginQrAuthSpec(it.pollIntervalMs.coerceAtLeast(PluginQrAuthSpec.MIN_POLL_INTERVAL_MS), it.hint)
    },
    supportsAuthStatus = supportsAuthStatus,
    supportsLogout = supportsLogout,
)

private fun PluginLxEnhancerInfo.toPersistedDto(): PersistedLxInfoDto = PersistedLxInfoDto(
    supportedSourceKeys = supportedSourceKeys.toList(),
    supportedQualitiesBySource = supportedQualitiesBySource.mapValues { (_, list) -> list.map { it.wireKey } },
)

private fun PersistedLxInfoDto?.toDomainLxInfo(
    pluginId: String,
    name: String,
    version: String?,
    author: String?,
    description: String?,
    srcUrl: String?,
    enabled: Boolean,
): PluginLxEnhancerInfo = PluginLxEnhancerInfo(
    pluginId = pluginId, name = name, version = version, author = author, description = description, srcUrl = srcUrl,
    supportedSourceKeys = this?.supportedSourceKeys.orEmpty().toImmutableSet(),
    supportedQualitiesBySource = this?.supportedQualitiesBySource.orEmpty().mapValues { (_, list) ->
        list.mapNotNull { AudioQualityTier.fromWireKey(it) }.toImmutableList()
    }.toImmutableMap(),
    enabled = enabled,
)
