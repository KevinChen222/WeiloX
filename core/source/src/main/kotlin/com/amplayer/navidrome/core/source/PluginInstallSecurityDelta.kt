package com.amplayer.navidrome.core.source

import java.util.Locale

/**
 * Security or trust-boundary change detected when replacing an already-installed plugin.
 */
enum class PluginSecurityTrigger {
    /**
     * Incoming plugin adds outbound domains, drops an allowlist, relaxes `allowPrivateNetwork`,
     * or enables `deriveHostsFromEndpointVariables`.
     */
    NETWORK_SCOPE_EXPANDED,

    /** Incoming plugin changes [PluginKind], expands declarative request headers, or adds write/auth capabilities. */
    SENSITIVE_CAPABILITY_OR_HEADERS_ADDED,

    /** Incoming plugin alters `webAuth`, `qrAuth`, or secret/sensitive `userVariables`. */
    AUTH_METHOD_CHANGED,

    /** Incoming semantic version is lower than the currently installed version. */
    VERSION_DOWNGRADE,

    /** Existing plugin is bound to a remote `srcUrl`, while incoming is local or points to a different URL. */
    SOURCE_CONFLICT,
}

/**
 * Security comparison between an optional currently [InstalledPlugin] and an incoming
 * [PluginPreviewInfo], shared by remote update checks, local imports, and automation flows.
 */
data class PluginInstallSecurityDelta(
    val isNewInstall: Boolean = false,
    val isContentUnchanged: Boolean = false,
    val triggers: Set<PluginSecurityTrigger> = emptySet(),
    val networkDiff: PluginPermissionDiff = PluginPermissionDiff.NONE,
    val addedCapabilities: List<String> = emptyList(),
    val kindChanged: Boolean = false,
    val headersExpanded: Boolean = false,
    val authChanges: List<String> = emptyList(),
    val existingVersion: String? = null,
    val incomingVersion: String? = null,
    val existingSrcUrl: String? = null,
    val incomingSrcUrl: String? = null,
) {
    /** True when any security trigger requires re-confirmation before overwriting an existing plugin. */
    val requiresReconfirmation: Boolean
        get() = triggers.isNotEmpty()

    /** True when either a brand-new installation or any security trigger requires user confirmation. */
    val requiresConfirmation: Boolean
        get() = isNewInstall || triggers.isNotEmpty()

    companion object {
        /**
         * Returns `true` when [existing] already has the exact same persisted SHA-256 content
         * digest as [incomingSha256].
         */
        fun isContentUnchanged(
            existing: InstalledPlugin?,
            incomingSha256: String,
        ): Boolean {
            val existingSha = existing?.contentSha256?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            val candidateSha = incomingSha256.trim().takeIf { it.isNotEmpty() } ?: return false
            return existingSha.equals(candidateSha, ignoreCase = true)
        }

        /**
         * Convenience overload comparing [existing] against [incoming]'s `sha256Digest`.
         */
        fun isContentUnchanged(
            existing: InstalledPlugin?,
            incoming: PluginPreviewInfo,
        ): Boolean = isContentUnchanged(existing, incoming.sha256Digest)

        /**
         * Evaluates all security re-confirmation triggers for installing [incoming] over [existing].
         */
        fun evaluate(
            existing: InstalledPlugin?,
            incoming: PluginPreviewInfo,
        ): PluginInstallSecurityDelta {
            val incomingUrl = incoming.srcUrl?.trim()?.takeIf { it.isNotEmpty() }
            if (existing == null) {
                return PluginInstallSecurityDelta(
                    isNewInstall = true,
                    isContentUnchanged = false,
                    incomingVersion = incoming.version?.trim()?.takeIf { it.isNotEmpty() },
                    incomingSrcUrl = incomingUrl,
                )
            }

            val triggers = LinkedHashSet<PluginSecurityTrigger>()
            val contentUnchanged = isContentUnchanged(existing, incoming.sha256Digest)

            val networkDiff = PluginPermissionDiff.compute(existing, incoming)
            if (networkDiff.requiresConfirmation) {
                triggers.add(PluginSecurityTrigger.NETWORK_SCOPE_EXPANDED)
            }

            val kindChanged = existing.kind != incoming.kind
            val effectiveIncomingCaps = if (incoming.kind == PluginKind.PRIMARY) {
                incoming.requestPolicy.normalized().applyTo(incoming.capabilities)
            } else {
                incoming.capabilities
            }
            val addedCapabilities = detectAddedSensitiveCapabilities(
                existing = existing.capabilities,
                incoming = effectiveIncomingCaps,
            )
            val headersExpanded = hasExpandedRequestHeaders(
                existingRules = existing.requestHeaders,
                incomingRules = incoming.requestHeaders,
            )
            if (kindChanged || addedCapabilities.isNotEmpty() || headersExpanded) {
                triggers.add(PluginSecurityTrigger.SENSITIVE_CAPABILITY_OR_HEADERS_ADDED)
            }

            val authChanges = detectAuthChanges(existing.authSpec, incoming.authSpec)
            if (authChanges.isNotEmpty()) {
                triggers.add(PluginSecurityTrigger.AUTH_METHOD_CHANGED)
            }

            val existingVer = existing.version?.trim()?.takeIf { it.isNotEmpty() }
            val incomingVer = incoming.version?.trim()?.takeIf { it.isNotEmpty() }
            val versionCmp = PluginHostVersionComparator.compare(incomingVer, existingVer)
            if (versionCmp != null && versionCmp < 0) {
                triggers.add(PluginSecurityTrigger.VERSION_DOWNGRADE)
            }

            val existingUrl = existing.srcUrl?.trim()?.takeIf { it.isNotEmpty() }
            if (existingUrl != null && (incomingUrl == null || existingUrl != incomingUrl)) {
                triggers.add(PluginSecurityTrigger.SOURCE_CONFLICT)
            }

            return PluginInstallSecurityDelta(
                isNewInstall = false,
                isContentUnchanged = contentUnchanged,
                triggers = triggers,
                networkDiff = networkDiff,
                addedCapabilities = addedCapabilities,
                kindChanged = kindChanged,
                headersExpanded = headersExpanded,
                authChanges = authChanges,
                existingVersion = existingVer,
                incomingVersion = incomingVer,
                existingSrcUrl = existingUrl,
                incomingSrcUrl = incomingUrl,
            )
        }

        private fun detectAddedSensitiveCapabilities(
            existing: SourceCapabilities,
            incoming: SourceCapabilities,
        ): List<String> {
            val added = ArrayList<String>()
            if (!existing.isDelegatedDrm && incoming.isDelegatedDrm) {
                added.add("playbackBackendMode=DELEGATED_DRM")
            }
            if (!existing.supportsUserAuth && incoming.supportsUserAuth) {
                added.add("supportsUserAuth")
            }
            if (!existing.supportsSongLikeMutation && incoming.supportsSongLikeMutation) {
                added.add("supportsSongLikeMutation")
            }
            if (!existing.supportsCollectionSaveMutation && incoming.supportsCollectionSaveMutation) {
                added.add("supportsCollectionSaveMutation")
            }
            if (!existing.supportsPlaylistCreate && incoming.supportsPlaylistCreate) {
                added.add("supportsPlaylistCreate")
            }
            if (!existing.supportsPlaylistEditTracks && incoming.supportsPlaylistEditTracks) {
                added.add("supportsPlaylistEditTracks")
            }
            if (!existing.supportsPlaylistDelete && incoming.supportsPlaylistDelete) {
                added.add("supportsPlaylistDelete")
            }
            if (!existing.supportsPlaylistRename && incoming.supportsPlaylistRename) {
                added.add("supportsPlaylistRename")
            }
            if (!existing.supportsPlaylistReorder && incoming.supportsPlaylistReorder) {
                added.add("supportsPlaylistReorder")
            }
            if (!existing.supportsSongRating && incoming.supportsSongRating) {
                added.add("supportsSongRating")
            }
            if (!existing.supportsRemotePlayQueue && incoming.supportsRemotePlayQueue) {
                added.add("supportsRemotePlayQueue")
            }
            return added
        }

        private data class NormalizedHeaderRule(
            val hosts: Set<String>,
            val kinds: Set<PluginRequestHeaderKind>,
            val headers: Map<String, String>,
        )

        private fun normalizeHeaderRules(rules: List<PluginRequestHeaderRule>): List<NormalizedHeaderRule> =
            rules.mapNotNull { rule ->
                val hosts = rule.hosts
                    .mapNotNull { HostAllowlistMatcher.normalizePattern(it, allowWildcardAll = false) }
                    .toSet()
                val headers = LinkedHashMap<String, String>()
                for ((rawName, value) in rule.headers) {
                    val key = rawName.trim().lowercase(Locale.ROOT)
                    if (key.isNotEmpty()) {
                        headers[key] = value
                    }
                }
                if (hosts.isEmpty() || rule.kinds.isEmpty() || headers.isEmpty()) {
                    null
                } else {
                    NormalizedHeaderRule(hosts = hosts, kinds = rule.kinds, headers = headers)
                }
            }

        private fun hasExpandedRequestHeaders(
            existingRules: List<PluginRequestHeaderRule>,
            incomingRules: List<PluginRequestHeaderRule>,
        ): Boolean {
            val normalizedIncoming = normalizeHeaderRules(incomingRules)
            if (normalizedIncoming.isEmpty()) return false
            val normalizedExisting = normalizeHeaderRules(existingRules)
            if (normalizedExisting.isEmpty()) return true

            for (incoming in normalizedIncoming) {
                for (host in incoming.hosts) {
                    for (kind in incoming.kinds) {
                        for ((headerName, headerValue) in incoming.headers) {
                            val covered = normalizedExisting.any { existing ->
                                kind in existing.kinds &&
                                    existing.headers[headerName] == headerValue &&
                                    isHostPatternCovered(host, existing.hosts)
                            }
                            if (!covered) return true
                        }
                    }
                }
            }
            return false
        }

        private fun isHostPatternCovered(
            candidatePattern: String,
            existingPatterns: Set<String>,
        ): Boolean {
            if (candidatePattern in existingPatterns) return true
            return if (candidatePattern.startsWith("*.")) {
                val base = candidatePattern.removePrefix("*.")
                existingPatterns.any { existing ->
                    existing.startsWith("*.") &&
                        HostAllowlistMatcher.matchesPattern(base, existing, allowWildcardAll = false)
                }
            } else {
                HostAllowlistMatcher.matchesAnyPattern(
                    host = candidatePattern,
                    patterns = existingPatterns,
                    allowWildcardAll = false,
                )
            }
        }

        private fun detectAuthChanges(
            existing: PluginAuthSpec,
            incoming: PluginAuthSpec,
        ): List<String> {
            val changes = ArrayList<String>()
            if (normalizeWebAuth(existing.webAuth) != normalizeWebAuth(incoming.webAuth)) {
                changes.add("webAuth")
            }
            if (normalizeQrAuth(existing.qrAuth) != normalizeQrAuth(incoming.qrAuth)) {
                changes.add("qrAuth")
            }

            val existingSensitiveVars = extractSensitiveUserVars(existing)
            val incomingSensitiveVars = extractSensitiveUserVars(incoming)
            if (existingSensitiveVars != incomingSensitiveVars) {
                changes.add("sensitiveUserVariables")
            }
            return changes
        }

        private data class NormalizedWebAuth(
            val loginUrl: String,
            val userAgent: String?,
            val cookieDomains: Set<String>,
            val requiredCookies: Set<String>,
            val captureCookies: Set<String>,
            val targetCookieVariable: String?,
            val successUrlPatterns: Set<String>,
            val autoCapture: Boolean,
        )

        private fun normalizeWebAuth(spec: PluginWebAuthSpec?): NormalizedWebAuth? {
            if (spec == null) return null
            return NormalizedWebAuth(
                loginUrl = spec.loginUrl.trim(),
                userAgent = spec.userAgent?.trim()?.takeIf { it.isNotEmpty() },
                cookieDomains = spec.cookieDomains
                    .mapNotNull { HostAllowlistMatcher.normalizePattern(it, allowWildcardAll = false) ?: it.trim().lowercase(Locale.ROOT).takeIf { s -> s.isNotEmpty() } }
                    .toSet(),
                requiredCookies = spec.requiredCookies.map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
                captureCookies = spec.captureCookies.map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
                targetCookieVariable = spec.targetCookieVariable?.trim()?.takeIf { it.isNotEmpty() },
                successUrlPatterns = spec.successUrlPatterns.map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
                autoCapture = spec.autoCapture,
            )
        }

        private fun normalizeQrAuth(spec: PluginQrAuthSpec?): Long? = spec?.pollIntervalMs

        private data class NormalizedSensitiveVar(
            val key: String,
            val type: PluginVariableType,
            val isSecret: Boolean,
            val safeHelpUrl: String?,
        )

        private fun extractSensitiveUserVars(authSpec: PluginAuthSpec): Map<String, NormalizedSensitiveVar> {
            val cookieVarKey = authSpec.webAuth?.targetCookieVariable?.trim()?.takeIf { it.isNotEmpty() }
            val result = LinkedHashMap<String, NormalizedSensitiveVar>()
            for (spec in authSpec.userVariables) {
                val key = spec.key.trim()
                if (spec.isSecret || (cookieVarKey != null && key == cookieVarKey)) {
                    result[key] = NormalizedSensitiveVar(
                        key = key,
                        type = spec.effectiveType,
                        isSecret = spec.isSecret,
                        safeHelpUrl = spec.safeHelpUrl,
                    )
                }
            }
            return result
        }
    }
}
