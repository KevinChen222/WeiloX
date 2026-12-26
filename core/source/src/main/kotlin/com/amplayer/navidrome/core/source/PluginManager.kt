package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

private val DEFAULT_AUTH_REVISION: StateFlow<Long> = MutableStateFlow(0L)
private val DEFAULT_INSTALLED_PACKAGES: StateFlow<ImmutableList<InstalledPluginPackage>> =
    MutableStateFlow(persistentListOf())

/**
 * Distinguishes primary catalog/playback plugin sources from optional stream-URL enhancers.
 */
@Serializable
enum class PluginKind {
    /** Standalone MusicFree-compatible primary source exposed as `plugin:<id>`. */
    PRIMARY,

    /** Optional LX Music v2.0+ high-quality stream-URL enhancer attachable to a primary source. */
    LX_ENHANCER,
}

/**
 * Packaging format of an installed or previewed plugin.
 */
@Serializable
enum class PluginPackageFormat {
    /** Classic single-file CommonJS `.js` script (MusicFree or LX Music v2.0+). */
    SINGLE_JS,

    /** Multi-file modular `.zip` / `.wlxplugin` package with `plugin.json` manifest. */
    ZIP_PACKAGE,
}

/**
 * Metadata describing an installed LX Music v2.0+ stream-URL enhancer script.
 */
data class PluginLxEnhancerInfo(
    val pluginId: String,
    val name: String,
    val version: String? = null,
    val author: String? = null,
    val description: String? = null,
    val srcUrl: String? = null,
    val supportedSourceKeys: ImmutableSet<String> = persistentSetOf(),
    val supportedQualitiesBySource: ImmutableMap<String, ImmutableList<AudioQualityTier>> = persistentMapOf(),
    val enabled: Boolean = true,
) {
    init {
        require(pluginId.isNotBlank()) { "PluginLxEnhancerInfo pluginId must not be blank" }
        require(name.isNotBlank()) { "PluginLxEnhancerInfo name must not be blank" }
    }
}

/**
 * Metadata and live runtime state for an installed plugin script (never holds raw secrets or cookies).
 */
data class InstalledPlugin(
    val pluginId: String,
    val serverId: ServerId = ServerId.forPlugin(pluginId),
    val name: String,
    val author: String? = null,
    val version: String? = null,
    val description: String? = null,
    val srcUrl: String? = null,
    val kind: PluginKind = PluginKind.PRIMARY,
    val enabled: Boolean = true,
    val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
    val supportedSearchTypes: ImmutableSet<PluginSearchType> = persistentSetOf(),
    val declaredDomains: ImmutableList<String> = persistentListOf(),
    val authSpec: PluginAuthSpec = PluginAuthSpec(),
    val authState: PluginAuthState = PluginAuthState(),
    val attachedEnhancerId: String? = null,
    val lxEnhancerInfo: PluginLxEnhancerInfo? = null,
    val installedAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
    val requestPolicy: PluginRequestPolicy = PluginRequestPolicy.DEFAULT,
    val scrobblePolicy: PluginScrobblePolicy = PluginScrobblePolicy.DEFAULT,
    val defaultAudioByteCachePolicy: StreamCachePolicy = StreamCachePolicy.ALLOW,
    val defaultUrlCachePolicy: StreamCachePolicy = StreamCachePolicy.NO_STORE,
    val networkPolicy: PluginNetworkPolicy = PluginNetworkPolicy.UNRESTRICTED,
    val requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
    val minHostVersion: String? = null,
    val availableUpdateVersion: String? = null,
    val lastUpdateCheckMs: Long = 0L,
    val packageFormat: PluginPackageFormat = PluginPackageFormat.SINGLE_JS,
    val iconFilePath: String? = null,
    val packageFileCount: Int = 1,
    val librarySections: ImmutableList<PluginLibrarySectionSpec> = persistentListOf(),
    val hiddenLibraryCategories: ImmutableList<String> = persistentListOf(),
    val customSearchTabs: ImmutableList<PluginCustomSearchTab> = persistentListOf(),
    val contentSha256: String? = null,
    val packageId: String = pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR),
    val instanceId: String? = pluginId.substringAfter(ServerId.INSTANCE_SEPARATOR, "").takeIf { it.isNotEmpty() },
    val supportsMultiInstance: Boolean = false,
) {
    init {
        require(pluginId.isNotBlank()) { "InstalledPlugin pluginId must not be blank" }
        require(name.isNotBlank()) { "InstalledPlugin name must not be blank" }
        require(packageFileCount >= 1) { "InstalledPlugin packageFileCount must be >= 1" }
        require(packageId.isNotBlank()) { "InstalledPlugin packageId must not be blank" }
    }

    val isPrimarySource: Boolean get() = kind == PluginKind.PRIMARY
    val isLxEnhancer: Boolean get() = kind == PluginKind.LX_ENHANCER
    val isZipPackage: Boolean get() = packageFormat == PluginPackageFormat.ZIP_PACKAGE
    val hasAvailableUpdate: Boolean get() = !availableUpdateVersion.isNullOrBlank()
    val isMultiInstance: Boolean get() = instanceId != null || supportsMultiInstance
}

/**
 * Summary model representing an installed plugin package template shared by 0..N isolated instances.
 */
data class InstalledPluginPackage(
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
    val capabilities: SourceCapabilities = SourceCapabilities(),
    val authSpec: PluginAuthSpec = PluginAuthSpec(),
    val networkPolicy: PluginNetworkPolicy = PluginNetworkPolicy(),
    val requestPolicy: PluginRequestPolicy = PluginRequestPolicy(),
    val scrobblePolicy: PluginScrobblePolicy = PluginScrobblePolicy.DEFAULT,
    val instanceScopeKeys: ImmutableList<String> = persistentListOf(),
    val installedAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
) {
    init {
        require(packageId.isNotBlank()) { "InstalledPluginPackage packageId must not be blank" }
        require(name.isNotBlank()) { "InstalledPluginPackage name must not be blank" }
        require(packageFileCount >= 1) { "InstalledPluginPackage packageFileCount must be >= 1" }
    }
}

/**
 * Parsed inspection preview shown to the user with a disclaimer before confirming plugin import.
 */
data class PluginPreviewInfo(
    val pluginId: String,
    val name: String,
    val author: String? = null,
    val version: String? = null,
    val description: String? = null,
    val srcUrl: String? = null,
    val kind: PluginKind = PluginKind.PRIMARY,
    val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
    val supportedSearchTypes: ImmutableSet<PluginSearchType> = persistentSetOf(),
    val declaredDomains: ImmutableList<String> = persistentListOf(),
    val authSpec: PluginAuthSpec = PluginAuthSpec(),
    val lxEnhancerInfo: PluginLxEnhancerInfo? = null,
    val sourceCode: String,
    val sha256Digest: String,
    val warnings: ImmutableList<String> = persistentListOf(),
    val replacesExistingPluginId: String? = null,
    val requestPolicy: PluginRequestPolicy = PluginRequestPolicy.DEFAULT,
    val scrobblePolicy: PluginScrobblePolicy = PluginScrobblePolicy.DEFAULT,
    val defaultAudioByteCachePolicy: StreamCachePolicy = StreamCachePolicy.ALLOW,
    val defaultUrlCachePolicy: StreamCachePolicy = StreamCachePolicy.NO_STORE,
    val networkPolicy: PluginNetworkPolicy = PluginNetworkPolicy.UNRESTRICTED,
    val requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
    val minHostVersion: String? = null,
    val packageFormat: PluginPackageFormat = PluginPackageFormat.SINGLE_JS,
    val iconBase64: String? = null,
    val packageFileCount: Int = 1,
    val packageBytesBase64: String? = null,
    val librarySections: ImmutableList<PluginLibrarySectionSpec> = persistentListOf(),
    val hiddenLibraryCategories: ImmutableList<String> = persistentListOf(),
    val customSearchTabs: ImmutableList<PluginCustomSearchTab> = persistentListOf(),
    val supportsMultiInstance: Boolean = false,
) {
    init {
        require(pluginId.isNotBlank()) { "PluginPreviewInfo pluginId must not be blank" }
        require(name.isNotBlank()) { "PluginPreviewInfo name must not be blank" }
        require(sourceCode.isNotBlank()) { "PluginPreviewInfo sourceCode must not be blank" }
        require(packageFileCount >= 1) { "PluginPreviewInfo packageFileCount must be >= 1" }
    }

    val isZipPackage: Boolean get() = packageFormat == PluginPackageFormat.ZIP_PACKAGE
}

/**
 * Result of checking remote update availability for a single URL-installed plugin.
 */
data class PluginUpdateAvailability(
    val pluginId: String,
    val currentVersion: String? = null,
    val availableVersion: String? = null,
    val hasUpdate: Boolean = false,
) {
    init {
        require(pluginId.isNotBlank()) { "PluginUpdateAvailability pluginId must not be blank" }
    }
}

/**
 * Options controlling commit behavior for [PluginManager.confirmInstallPlugin].
 */
data class PluginInstallOptions(
    /**
     * When `true` and the incoming preview has no remote `srcUrl`, preserves the currently
     * installed plugin's `srcUrl` instead of clearing it to local-only.
     */
    val preserveExistingSrcUrl: Boolean = false,
    /**
     * Controls whether installing a multi-instance package with no existing instances creates a
     * default placeholder instance. When `null`, defaults to `!preview.supportsMultiInstance`.
     */
    val autoCreateInstance: Boolean? = null,
)

/**
 * Outcome returned after committing a previewed plugin installation or remote URL update.
 *
 * When a multi-instance package is installed with `autoCreateInstance = false` and zero existing
 * instances, [createdInstance] is `false`, [installedPackage] describes the registered shared
 * package template, and [plugin] carries a non-enabled template summary (`instanceId = null`).
 */
data class PluginImportResult(
    val plugin: InstalledPlugin,
    val replacedExisting: Boolean = false,
    val warnings: ImmutableList<String> = persistentListOf(),
    val installedPackage: InstalledPluginPackage? = null,
    val createdInstance: Boolean = true,
)

/**
 * Portable, secret-free plugin manifest record included in Backup v5 exports.
 * Cookies, tokens, and `userVariables` are intentionally excluded by design.
 *
 * [localScriptSource] (for local single-file `.js` plugins) and [localPackageBase64] (for local
 * `.zip` / `.wlxplugin` packages `<= 2 MiB`) are populated only when the user explicitly opts in
 * via `exportBackupManifest(includeLocalScripts = true)` for local-file-imported plugins
 * (`srcUrl.isNullOrBlank()`), and never contain runtime credentials or cookies.
 */
@Serializable
data class PluginBackupEntry(
    val pluginId: String,
    val name: String = "",
    val srcUrl: String? = null,
    val version: String? = null,
    val enabled: Boolean = true,
    val attachedEnhancerId: String? = null,
    val kind: PluginKind = PluginKind.PRIMARY,
    val localScriptSource: String? = null,
    val localPackageBase64: String? = null,
    val packageId: String? = null,
    val instanceId: String? = null,
    val instanceName: String? = null,
    val supportsMultiInstance: Boolean = false,
)

/**
 * Lifecycle, configuration, 3-state authentication, enhancer attachment, snapshot storage, and
 * secret-free backup coordinator for user-imported source plugins.
 */
interface PluginManager : PluginSessionIsolator, PluginSnapshotStorageController {
    val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>>

    /** Installed plugin packages (1 entry per shared `.js`/`.zip` package, independent of instance count). */
    val installedPackages: StateFlow<ImmutableList<InstalledPluginPackage>>
        get() = DEFAULT_INSTALLED_PACKAGES

    /**
     * Monotonically increasing revision bumped whenever any plugin's authentication state changes
     * (login, credential save, status refresh changing auth/account, or logout).
     */
    val authRevision: StateFlow<Long>
        get() = DEFAULT_AUTH_REVISION

    suspend fun previewPluginFromSource(
        sourceCode: String,
        srcUrl: String? = null,
    ): Result<PluginPreviewInfo>

    /**
     * Inspects raw bytes of either a `.zip` / `.wlxplugin` multi-file modular plugin package
     * (detected via ZIP local header magic `PK\x03\x04`) or a UTF-8 single-file `.js` script.
     */
    suspend fun previewPluginFromBytes(
        bytes: ByteArray,
        fileName: String? = null,
        srcUrl: String? = null,
    ): Result<PluginPreviewInfo> = previewPluginFromSource(
        sourceCode = bytes.toString(Charsets.UTF_8),
        srcUrl = srcUrl,
    )

    suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo>

    suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult>

    /**
     * Commits a previewed plugin installation or update with explicit [PluginInstallOptions].
     */
    suspend fun confirmInstallPlugin(
        preview: PluginPreviewInfo,
        options: PluginInstallOptions,
    ): Result<PluginImportResult> = confirmInstallPlugin(preview)

    /**
     * Commits a previewed plugin installation or update with explicit [autoCreateInstance] override.
     * When [autoCreateInstance] is `null`, defaults to `!preview.supportsMultiInstance`.
     */
    suspend fun confirmInstallPlugin(
        preview: PluginPreviewInfo,
        options: PluginInstallOptions = PluginInstallOptions(),
        autoCreateInstance: Boolean?,
    ): Result<PluginImportResult> = confirmInstallPlugin(
        preview = preview,
        options = options.copy(autoCreateInstance = autoCreateInstance ?: options.autoCreateInstance),
    )

    suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult>

    /**
     * Checks a URL-installed plugin for remote updates and applies immediately when network
     * permissions did not expand; returns [PluginUpdateResult.RequiresConfirmation] when newly
     * added domains or relaxed private-network access require explicit user approval.
     */
    suspend fun checkPluginUpdateFromUrl(pluginId: String): Result<PluginUpdateResult> =
        updatePluginFromUrl(pluginId).map { result ->
            PluginUpdateResult.Updated(result.plugin)
        }

    /** Commits a previously previewed update returned via [PluginUpdateResult.RequiresConfirmation]. */
    suspend fun confirmPluginUpdate(preview: PluginPreviewInfo): Result<PluginImportResult> =
        confirmInstallPlugin(preview)

    /**
     * Checks installed URL-backed plugins for newer versions (throttled to 24h unless [force] is `true`).
     */
    suspend fun checkPluginUpdates(force: Boolean = false): List<PluginUpdateAvailability> =
        emptyList()

    suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit>

    suspend fun uninstallPlugin(pluginId: String): Result<Unit>

    /**
     * Installs or upgrades a `.zip`/`.wlxplugin` package.
     * When [autoCreateInstance] is `false` and the manifest declares `supportsMultiInstance = true`,
     * registers the shared package without creating a default instance.
     */
    suspend fun installFromZipBytes(
        rawZipBytes: ByteArray,
        srcUrl: String? = null,
        autoCreateInstance: Boolean = true,
    ): Result<InstalledPluginPackage> =
        Result.failure(UnsupportedOperationException("Package install unavailable"))

    /**
     * Creates a new isolated instance (`plugin:<packageId>@<instanceId>`) bound to an already-installed
     * multi-instance package. Generates a deterministic collision-free `instanceId` (`inst_<8hex>`)
     * when [instanceId] is `null`.
     */
    suspend fun createInstance(
        packageId: String,
        instanceName: String,
        instanceId: String? = null,
        initialUserVariables: Map<String, String> = emptyMap(),
    ): Result<InstalledPlugin> =
        Result.failure(UnsupportedOperationException("Multi-instance plugins unavailable"))

    suspend fun renameInstance(
        instanceScopeKey: String,
        newName: String,
    ): Result<InstalledPlugin> =
        Result.failure(UnsupportedOperationException("Multi-instance plugins unavailable"))

    /**
     * Deletes a single instance's isolated state (secrets, cookies, snapshots, TOFU pins, traffic state)
     * without uninstalling the shared package when other instances exist or the package is multi-instance.
     */
    suspend fun deleteInstance(instanceScopeKey: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("Multi-instance plugins unavailable"))

    /**
     * Removes unconfigured default `inst_*` placeholder instances (`!authState.loggedIn`, empty
     * `userVariables`, and default package display name) for [packageId] whenever at least one
     * sibling configured instance already exists for that package. Returns the count removed.
     */
    suspend fun pruneUnconfiguredGhostInstances(packageId: String): Int = 0

    /** Uninstalls the shared package AND deletes every instance bound to [packageId]. */
    suspend fun uninstallPackage(packageId: String): Result<Unit> = uninstallPlugin(packageId)

    suspend fun attachEnhancer(
        primaryPluginId: String,
        enhancerPluginId: String?,
    ): Result<Unit>

    suspend fun getUserVariables(pluginId: String): Map<String, String>

    suspend fun saveUserVariables(
        pluginId: String,
        values: Map<String, String>,
    ): Result<PluginAuthState>

    suspend fun startQrLogin(pluginId: String): Result<PluginQrSession>

    suspend fun pollQrLogin(
        pluginId: String,
        key: String,
    ): Result<PluginQrPollResult>

    suspend fun submitWebAuthCookies(
        pluginId: String,
        cookiesByDomain: Map<String, Map<String, String>>,
        rawCookieHeader: String? = null,
    ): Result<PluginAuthState>

    /**
     * Submits WebView-captured cookies together with optional non-secret browser session identity
     * (`userAgent` / `acceptLanguage`) so subsequent plugin HTTP calls match the login session.
     */
    suspend fun submitWebAuthCookies(
        pluginId: String,
        cookiesByDomain: Map<String, Map<String, String>>,
        rawCookieHeader: String?,
        sessionMetadata: PluginWebAuthSessionMetadata?,
    ): Result<PluginAuthState> = submitWebAuthCookies(
        pluginId = pluginId,
        cookiesByDomain = cookiesByDomain,
        rawCookieHeader = rawCookieHeader,
    )

    suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState>

    suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState>

    /**
     * Exports the secret-free plugin backup manifest.
     *
     * When [includeLocalScripts] is `true`, plugins without a remote [InstalledPlugin.srcUrl]
     * include their raw `.js` script text in [PluginBackupEntry.localScriptSource] so users can
     * restore local plugins across devices without re-importing files. Cookies, tokens, and
     * `userVariables` are NEVER exported regardless of this flag.
     */
    suspend fun exportBackupManifest(includeLocalScripts: Boolean = false): List<PluginBackupEntry>

    suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int>

    /**
     * Re-resolves localized metadata (name, description, userVariables, librarySections,
     * customSearchTabs, auth hints) for all installed plugins from persisted package/script
     * resources when the app language changes, without reinstalling or clearing credentials.
     */
    suspend fun refreshLocalizedMetadata() {}

    /**
     * Evicts reconstructible main-process caches (in-memory JS script/package module strings and
     * inactive plugin SWR snapshot memory slots) while keeping disk files warm.
     */
    fun trimMemory(keepActivePluginId: String? = null) {}

    /**
     * Returns the probed local device audio decoder and MediaDrm capability snapshot used during
     * plugin stream resolution and diagnostic reporting.
     */
    fun deviceAudioCapabilities(): DeviceAudioCapabilities = DeviceAudioCapabilities()
}

fun List<InstalledPlugin>.primarySources(): List<InstalledPlugin> =
    filter { it.isPrimarySource }

fun List<InstalledPlugin>.lxEnhancers(): List<InstalledPlugin> =
    filter { it.isLxEnhancer }
