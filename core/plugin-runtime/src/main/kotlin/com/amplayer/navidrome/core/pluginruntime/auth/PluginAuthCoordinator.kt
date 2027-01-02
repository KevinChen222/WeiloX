package com.amplayer.navidrome.core.pluginruntime.auth

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.bool
import com.amplayer.navidrome.core.pluginruntime.adapter.int
import com.amplayer.navidrome.core.pluginruntime.adapter.str
import com.amplayer.navidrome.core.pluginruntime.adapter.strList
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginScriptException
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedCookieJar
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginQrStatus
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginWebAuthSessionMetadata
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray

@Serializable
private data class PersistedAuthStateDto(
    val loggedIn: Boolean = false,
    val accountId: String? = null,
    val nickname: String? = null,
    val avatarUrl: String? = null,
    val vipLabel: String? = null,
    val message: String? = null,
    val updatedAtMs: Long = 0L,
    val sessionUserAgent: String? = null,
    val sessionAcceptLanguage: String? = null,
) {
    fun toDomain(): PluginAuthState = PluginAuthState(
        loggedIn = loggedIn,
        account = if (accountId != null || nickname != null || avatarUrl != null || vipLabel != null) {
            PluginAccountInfo(
                id = accountId,
                nickname = nickname,
                avatarUrl = avatarUrl,
                vipLabel = vipLabel,
            )
        } else {
            null
        },
        message = message,
        updatedAtMs = updatedAtMs,
    )

    fun toSessionMetadata(): PluginWebAuthSessionMetadata? {
        val ua = sessionUserAgent?.trim()?.takeIf { it.isNotEmpty() }
        val lang = sessionAcceptLanguage?.trim()?.takeIf { it.isNotEmpty() }
        if (ua == null && lang == null) return null
        return PluginWebAuthSessionMetadata(userAgent = ua, acceptLanguage = lang)
    }

    companion object {
        fun fromDomain(
            state: PluginAuthState,
            sessionMetadata: PluginWebAuthSessionMetadata? = null,
        ): PersistedAuthStateDto = PersistedAuthStateDto(
            loggedIn = state.loggedIn,
            accountId = state.account?.id,
            nickname = state.account?.nickname,
            avatarUrl = state.account?.avatarUrl,
            vipLabel = state.account?.vipLabel,
            message = state.message,
            updatedAtMs = state.updatedAtMs,
            sessionUserAgent = sessionMetadata?.userAgent?.trim()?.takeIf { it.isNotEmpty() },
            sessionAcceptLanguage = sessionMetadata?.acceptLanguage?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}

/**
 * Generic MeiloX 3-state authentication host coordinator:
 * 1. Encrypted `userVariables` storage synced with `env.getUserVariables()` and CookieJar.
 * 2. Isolated WebView `webAuth` cookie ingestion -> encrypted CookieJar + synced `userVariables`.
 * 3. QR login lifecycle (`startQrLogin` -> `pollQrLogin` -> auto-persist cookies/vars/profile).
 */
class PluginAuthCoordinator(
    private val adapter: MusicFreePluginAdapter,
    private val fileStore: PluginEncryptedFileStore,
    private val cookieJarRegistry: PluginCookieJarRegistry,
    private val userVariablesStore: PluginUserVariablesStore,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun loadPersistedAuthStateDto(pluginId: String): PersistedAuthStateDto? {
        val raw = fileStore.readDecryptedText(pluginId, AUTH_STATE_FILE_NAME) ?: return null
        return runCatching { json.decodeFromString(PersistedAuthStateDto.serializer(), raw) }.getOrNull()
    }

    fun loadPersistedAuthState(pluginId: String): PluginAuthState =
        loadPersistedAuthStateDto(pluginId)?.toDomain() ?: PluginAuthState()

    fun loadPersistedSessionMetadata(pluginId: String): PluginWebAuthSessionMetadata? =
        loadPersistedAuthStateDto(pluginId)?.toSessionMetadata()

    fun getUserVariables(pluginId: String): Map<String, String> =
        userVariablesStore.getVariables(pluginId)

    suspend fun saveUserVariables(
        pluginId: String,
        scriptCode: String,
        authSpec: PluginAuthSpec,
        values: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): PluginAuthState {
        val nonEmptyCount = values.values.count { it.isNotBlank() }
        val keyNames = values.keys.sorted().joinToString(",")
        diagnosticLogger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.AUTH,
            pluginId = pluginId,
            event = "save_user_variables",
            message = "Saved user variables (keys=${values.size}, nonEmpty=$nonEmptyCount)",
            detail = if (keyNames.isNotEmpty()) "keys=[$keyNames]" else "keys=[]",
        )
        userVariablesStore.saveVariables(pluginId, values)
        syncManualVariablesIntoCookieJar(pluginId, authSpec, values)
        return refreshAuthStatus(pluginId, scriptCode, authSpec, codeBundle = codeBundle)
    }

    suspend fun submitWebAuthCookies(
        pluginId: String,
        scriptCode: String,
        authSpec: PluginAuthSpec,
        cookiesByDomain: Map<String, Map<String, String>>,
        rawCookieHeader: String? = null,
        codeBundle: PluginCodeBundle? = null,
        sessionMetadata: PluginWebAuthSessionMetadata? = null,
    ): PluginAuthState {
        val webSpec = authSpec.webAuth
        val defaultDomains = webSpec?.cookieDomains?.toList().orEmpty()
        val cookieJar = cookieJarRegistry.cookieJarFor(pluginId)
        cookieJar.importCookies(
            cookiesByDomain = cookiesByDomain,
            rawCookieHeader = rawCookieHeader,
            defaultDomains = defaultDomains,
            clearBeforeImport = true,
        )

        val flatCookies = LinkedHashMap<String, String>()
        cookiesByDomain.values.forEach { map -> flatCookies.putAll(map) }
        if (!rawCookieHeader.isNullOrBlank()) {
            flatCookies.putAll(PluginEncryptedCookieJar.parseCookieHeaderPairs(rawCookieHeader))
        }
        val allDomains = (cookiesByDomain.keys + defaultDomains).distinct().sorted()
        diagnosticLogger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.AUTH,
            pluginId = pluginId,
            event = "web_auth_cookies",
            message = "Submitted WebView auth cookies (domains=${allDomains.size}, cookies=${flatCookies.size})",
            detail = "domains=[${allDomains.joinToString(",")}]",
        )
        syncCapturedCookiesToUserVariables(
            pluginId = pluginId,
            authSpec = authSpec,
            capturedCookies = flatCookies,
            rawCookieHeader = rawCookieHeader,
            domains = defaultDomains,
        )

        val effectiveUa = sessionMetadata?.userAgent?.trim()?.takeIf { it.isNotEmpty() }
            ?: webSpec?.userAgent?.trim()?.takeIf { it.isNotEmpty() }
        val effectiveLang = sessionMetadata?.acceptLanguage?.trim()?.takeIf { it.isNotEmpty() }
        val effectiveSessionMetadata = if (effectiveUa != null || effectiveLang != null) {
            PluginWebAuthSessionMetadata(userAgent = effectiveUa, acceptLanguage = effectiveLang)
        } else {
            null
        }
        return refreshAuthStatusInternal(
            pluginId = pluginId,
            scriptCode = scriptCode,
            authSpec = authSpec,
            codeBundle = codeBundle,
            hasSessionMetadataOverride = true,
            sessionMetadataOverride = effectiveSessionMetadata,
        )
    }

    suspend fun startQrLogin(
        pluginId: String,
        scriptCode: String,
        codeBundle: PluginCodeBundle? = null,
    ): PluginQrSession {
        val vars = userVariablesStore.getVariables(pluginId)
        val raw = try {
            adapter.callMethod(
                pluginId = pluginId,
                scriptCode = scriptCode,
                userVariables = vars,
                methodPath = "qrAuth.createQr",
                args = JsonArray(emptyList()),
                codeBundle = codeBundle,
            )
        } catch (t: Throwable) {
            diagnosticLogger.log(
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.AUTH,
                pluginId = pluginId,
                event = "qr_login_start_failed",
                message = "QR login start failed: ${t.message ?: t.javaClass.simpleName}",
            )
            throw t
        }
        val obj = raw as? JsonObject
            ?: throw PluginScriptException("qrAuth.createQr() returned empty result")
        val key = obj.str("key")?.takeIf { it.isNotBlank() }
            ?: throw PluginScriptException("qrAuth.createQr() missing 'key'")
        val qrUrl = obj.str("qrUrl")?.takeIf { it.isNotBlank() }
            ?: throw PluginScriptException("qrAuth.createQr() missing 'qrUrl'")
        val expiresInSec = obj.int("expiresInSec")
        diagnosticLogger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.AUTH,
            pluginId = pluginId,
            event = "qr_login_start",
            message = "QR login session created (expiresInSec=${expiresInSec ?: "unknown"})",
        )
        return PluginQrSession(key = key, qrUrl = qrUrl, expiresInSec = expiresInSec)
    }

    suspend fun pollQrLogin(
        pluginId: String,
        scriptCode: String,
        authSpec: PluginAuthSpec,
        key: String,
        codeBundle: PluginCodeBundle? = null,
    ): Pair<PluginQrPollResult, PluginAuthState?> {
        val vars = userVariablesStore.getVariables(pluginId)
        val raw = adapter.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = vars,
            methodPath = "qrAuth.pollQr",
            args = buildJsonArray { add(JsonPrimitive(key)) },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: return PluginQrPollResult(status = PluginQrStatus.ERROR, message = "Empty QR poll response") to null

        var status = parseQrStatus(obj.str("status"))
        var message = obj.str("message")
        var account = parseAccountInfo(obj["account"] as? JsonObject)
            ?: parseTopLevelAccountFallback(obj)
        var updatedAuthState: PluginAuthState? = null

        if (status == PluginQrStatus.AUTHORIZED) {
            val domains = obj.strList("cookieDomains")
                .ifEmpty { authSpec.webAuth?.cookieDomains?.toList().orEmpty() }
            val cookiesMap = MusicFreePluginAdapter.parseStringMap(obj["cookies"] as? JsonObject)
            val cookieHeader = obj.str("cookieHeader")
            val returnedVars = MusicFreePluginAdapter.parseStringMap(obj["userVariables"] as? JsonObject)

            if (cookiesMap.isNotEmpty() || !cookieHeader.isNullOrBlank()) {
                val byDomain = if (domains.isNotEmpty() && cookiesMap.isNotEmpty()) {
                    domains.associateWith { cookiesMap }
                } else {
                    emptyMap()
                }
                cookieJarRegistry.cookieJarFor(pluginId).importCookies(
                    cookiesByDomain = byDomain,
                    rawCookieHeader = cookieHeader,
                    defaultDomains = domains,
                    clearBeforeImport = true,
                )
            }

            if (returnedVars.isNotEmpty()) {
                userVariablesStore.mergeVariables(pluginId, returnedVars)
            }
            syncCapturedCookiesToUserVariables(
                pluginId = pluginId,
                authSpec = authSpec,
                capturedCookies = cookiesMap,
                rawCookieHeader = cookieHeader,
                domains = domains,
            )

            updatedAuthState = if (account != null) {
                val pollState = PluginAuthState(
                    loggedIn = true,
                    account = account,
                    message = message,
                    updatedAtMs = clockMs(),
                )
                if (account.id.isNullOrBlank() && authSpec.supportsAuthStatus) {
                    val refreshed = runSuspendCatching {
                        refreshAuthStatus(pluginId, scriptCode, authSpec, codeBundle = codeBundle)
                    }.getOrNull()
                    val resolvedAccount = mergeQrAndRefreshedAccount(pollAccount = account, refreshed = refreshed)
                    if (refreshed != null && refreshed.loggedIn && resolvedAccount != null) {
                        account = resolvedAccount
                        refreshed.copy(
                            account = resolvedAccount,
                            message = message ?: refreshed.message,
                        ).also { persistAuthState(pluginId, it) }
                    } else {
                        pollState.also { persistAuthState(pluginId, it) }
                    }
                } else {
                    pollState.also { persistAuthState(pluginId, it) }
                }
            } else {
                val refreshed = refreshAuthStatus(pluginId, scriptCode, authSpec, codeBundle = codeBundle)
                if (refreshed.loggedIn) {
                    account = refreshed.account
                    refreshed
                } else {
                    val receivedFreshCredentials = cookiesMap.isNotEmpty() ||
                        !cookieHeader.isNullOrBlank() ||
                        returnedVars.isNotEmpty()
                    val required = authSpec.webAuth?.requiredCookies.orEmpty()
                    val latestVars = userVariablesStore.getVariables(pluginId)
                    val jarCookies = cookieJarRegistry.cookieJarFor(pluginId).snapshotCookieMap()
                    val hasRequiredCookies = receivedFreshCredentials && required.isNotEmpty() && required.all { reqKey ->
                        !jarCookies[reqKey].isNullOrBlank() || !latestVars[reqKey].isNullOrBlank()
                    }
                    if (hasRequiredCookies) {
                        val effective = refreshed.copy(
                            loggedIn = true,
                            message = message ?: refreshed.message,
                            updatedAtMs = clockMs(),
                        )
                        account = effective.account
                        persistAuthState(pluginId, effective)
                        effective
                    } else {
                        status = PluginQrStatus.ERROR
                        message = refreshed.message?.takeIf { it.isNotBlank() } ?: localizedQrInvalidCredentialsMessage()
                        refreshed
                    }
                }
            }
        }

        if (status != PluginQrStatus.WAITING) {
            diagnosticLogger.log(
                level = if (status == PluginQrStatus.ERROR) PluginLogLevel.WARN else PluginLogLevel.INFO,
                category = PluginLogCategory.AUTH,
                pluginId = pluginId,
                event = "qr_login_poll",
                message = "QR poll status=${status.name} hasAccount=${account != null}",
                detail = message?.takeIf { it.isNotBlank() },
            )
        }

        return PluginQrPollResult(
            status = status,
            message = message,
            account = account,
        ) to updatedAuthState
    }

    suspend fun refreshAuthStatus(
        pluginId: String,
        scriptCode: String,
        authSpec: PluginAuthSpec,
        codeBundle: PluginCodeBundle? = null,
    ): PluginAuthState = refreshAuthStatusInternal(
        pluginId = pluginId,
        scriptCode = scriptCode,
        authSpec = authSpec,
        codeBundle = codeBundle,
        hasSessionMetadataOverride = false,
        sessionMetadataOverride = null,
    )

    private suspend fun refreshAuthStatusInternal(
        pluginId: String,
        scriptCode: String,
        authSpec: PluginAuthSpec,
        codeBundle: PluginCodeBundle?,
        hasSessionMetadataOverride: Boolean,
        sessionMetadataOverride: PluginWebAuthSessionMetadata?,
    ): PluginAuthState {
        val now = clockMs()
        val vars = userVariablesStore.getVariables(pluginId)
        val previousDto = loadPersistedAuthStateDto(pluginId)
        val previous = previousDto?.toDomain() ?: PluginAuthState()
        val effectiveSessionMetadata = if (hasSessionMetadataOverride) {
            sessionMetadataOverride
        } else {
            previousDto?.toSessionMetadata()
        }
        val state = if (authSpec.supportsAuthStatus) {
            var explicitAuthFailure: PluginSourceException? = null
            val raw = try {
                adapter.callMethod(
                    pluginId = pluginId,
                    scriptCode = scriptCode,
                    userVariables = vars,
                    methodPath = "getAuthStatus",
                    args = JsonArray(emptyList()),
                    codeBundle = codeBundle,
                ) as? JsonObject
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (sourceErr: PluginSourceException) {
                if (sourceErr.code in EXPLICIT_UNAUTHENTICATED_ERROR_CODES) {
                    explicitAuthFailure = sourceErr
                }
                null
            } catch (_: Throwable) {
                null
            }

            when {
                raw != null -> PluginAuthState(
                    loggedIn = raw.bool("loggedIn") ?: false,
                    account = parseAccountInfo(raw["account"] as? JsonObject),
                    message = raw.str("message"),
                    updatedAtMs = now,
                )
                explicitAuthFailure != null -> PluginAuthState(
                    loggedIn = false,
                    account = null,
                    message = explicitAuthFailure.message,
                    updatedAtMs = now,
                )
                else -> preserveAccountOnOfflineInference(
                    inferred = inferAuthStateFromLocalCredentials(pluginId, authSpec, vars, now),
                    previous = previous,
                )
            }
        } else {
            preserveAccountOnOfflineInference(
                inferred = inferAuthStateFromLocalCredentials(pluginId, authSpec, vars, now),
                previous = previous,
            )
        }

        persistAuthState(pluginId, state, sessionMetadata = effectiveSessionMetadata)
        diagnosticLogger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.AUTH,
            pluginId = pluginId,
            event = "auth_status",
            message = "Auth status refreshed: loggedIn=${state.loggedIn}",
            detail = listOfNotNull(
                state.account?.nickname?.takeIf { it.isNotBlank() }?.let { "account=$it" },
                state.message?.takeIf { it.isNotBlank() }?.let { "msg=$it" },
            ).joinToString(" ").takeIf { it.isNotEmpty() },
        )
        return state
    }

    private fun mergeQrAndRefreshedAccount(
        pollAccount: PluginAccountInfo,
        refreshed: PluginAuthState?,
    ): PluginAccountInfo? {
        if (refreshed == null || !refreshed.loggedIn) return null
        val refreshedAccount = refreshed.account ?: return pollAccount
        return PluginAccountInfo(
            id = refreshedAccount.id?.trim()?.takeIf { it.isNotEmpty() } ?: pollAccount.id,
            nickname = refreshedAccount.nickname?.trim()?.takeIf { it.isNotEmpty() } ?: pollAccount.nickname,
            avatarUrl = refreshedAccount.avatarUrl ?: pollAccount.avatarUrl,
            vipLabel = refreshedAccount.vipLabel ?: pollAccount.vipLabel,
        )
    }

    private fun preserveAccountOnOfflineInference(
        inferred: PluginAuthState,
        previous: PluginAuthState,
    ): PluginAuthState = if (inferred.loggedIn && previous.loggedIn && previous.account != null) {
        inferred.copy(
            account = previous.account,
            message = previous.message,
        )
    } else {
        inferred
    }

    suspend fun logoutPlugin(
        pluginId: String,
        scriptCode: String,
        authSpec: PluginAuthSpec,
        codeBundle: PluginCodeBundle? = null,
    ): PluginAuthState {
        if (authSpec.supportsLogout) {
            val vars = userVariablesStore.getVariables(pluginId)
            runSuspendCatching {
                adapter.callMethod(
                    pluginId = pluginId,
                    scriptCode = scriptCode,
                    userVariables = vars,
                    methodPath = "logout",
                    args = JsonArray(emptyList()),
                    codeBundle = codeBundle,
                )
            }
        }
        cookieJarRegistry.clearPlugin(pluginId)
        userVariablesStore.clearVariables(pluginId)
        val cleared = PluginAuthState(loggedIn = false, account = null, message = null, updatedAtMs = clockMs())
        persistAuthState(pluginId, cleared, sessionMetadata = null)
        diagnosticLogger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.AUTH,
            pluginId = pluginId,
            event = "logout",
            message = "Plugin signed out and local credentials cleared",
        )
        return cleared
    }

    fun clearAllAuthData(pluginId: String) {
        cookieJarRegistry.clearPlugin(pluginId)
        userVariablesStore.clearVariables(pluginId)
        fileStore.deleteFile(pluginId, AUTH_STATE_FILE_NAME)
    }

    private fun syncManualVariablesIntoCookieJar(
        pluginId: String,
        authSpec: PluginAuthSpec,
        values: Map<String, String>,
    ) {
        val webSpec = authSpec.webAuth ?: return
        val domains = webSpec.cookieDomains.toList()
        if (domains.isEmpty()) return

        val cookieJar = cookieJarRegistry.cookieJarFor(pluginId)
        val rawCookieHeader = webSpec.targetCookieVariable?.let { values[it] }
            ?: values["cookie"]
            ?: values["Cookie"]
        val directCookies = LinkedHashMap<String, String>()
        val targetNames = (webSpec.captureCookies + webSpec.requiredCookies).toSet()
        for (name in targetNames) {
            values[name]?.takeIf { it.isNotBlank() }?.let { directCookies[name] = it }
        }
        if (directCookies.isEmpty() && rawCookieHeader.isNullOrBlank()) return
        cookieJar.importCookies(
            cookiesByDomain = if (directCookies.isNotEmpty()) domains.associateWith { directCookies } else emptyMap(),
            rawCookieHeader = rawCookieHeader,
            defaultDomains = domains,
        )
    }

    private fun syncCapturedCookiesToUserVariables(
        pluginId: String,
        authSpec: PluginAuthSpec,
        capturedCookies: Map<String, String>,
        rawCookieHeader: String?,
        domains: List<String>,
    ) {
        val updates = LinkedHashMap<String, String>()
        val webSpec = authSpec.webAuth
        val declaredVarKeys = authSpec.userVariables.map { it.key }.toSet()
        val captureSet = webSpec?.captureCookies?.toSet().orEmpty()

        val mergedCaptured = LinkedHashMap<String, String>()
        if (!rawCookieHeader.isNullOrBlank()) {
            mergedCaptured.putAll(PluginEncryptedCookieJar.parseCookieHeaderPairs(rawCookieHeader))
        }
        mergedCaptured.putAll(capturedCookies)
        for ((k, v) in mergedCaptured) {
            if (v.isBlank()) continue
            if (k in captureSet || k in declaredVarKeys) {
                updates[k] = v
            }
        }
        val targetVar = webSpec?.targetCookieVariable?.takeIf { it.isNotBlank() }
        if (targetVar != null) {
            val header = rawCookieHeader?.takeIf { it.isNotBlank() }
                ?: cookieJarRegistry.cookieJarFor(pluginId).snapshotCookieHeaderForDomains(domains)
            if (header.isNotBlank()) {
                updates[targetVar] = header
            }
        }
        if (updates.isNotEmpty()) {
            userVariablesStore.mergeVariables(pluginId, updates)
        }
    }

    private fun inferAuthStateFromLocalCredentials(
        pluginId: String,
        authSpec: PluginAuthSpec,
        vars: Map<String, String>,
        nowMs: Long,
    ): PluginAuthState {
        val jarCookies = cookieJarRegistry.cookieJarFor(pluginId).snapshotCookieMap()
        val required = authSpec.webAuth?.requiredCookies.orEmpty()
        val loggedIn = when {
            required.isNotEmpty() -> required.all { key ->
                !jarCookies[key].isNullOrBlank() || !vars[key].isNullOrBlank()
            }
            else -> vars.values.any { it.isNotBlank() } || jarCookies.isNotEmpty()
        }
        return PluginAuthState(loggedIn = loggedIn, updatedAtMs = nowMs)
    }

    private fun persistAuthState(
        pluginId: String,
        state: PluginAuthState,
        sessionMetadata: PluginWebAuthSessionMetadata? = loadPersistedSessionMetadata(pluginId),
    ) {
        val serialized = json.encodeToString(
            PersistedAuthStateDto.serializer(),
            PersistedAuthStateDto.fromDomain(state, sessionMetadata),
        )
        fileStore.writeEncryptedText(pluginId, AUTH_STATE_FILE_NAME, serialized)
    }

    private fun parseAccountInfo(obj: JsonObject?): PluginAccountInfo? {
        if (obj == null) return null
        val id = obj.str("id")
        val nickname = obj.str("nickname") ?: obj.str("name")
        val avatarUrl = MusicFreePluginAdapter.normalizeHttpUrl(obj.str("avatarUrl") ?: obj.str("avatar"))
        val vipLabel = obj.str("vipLabel")
        if (id == null && nickname == null && avatarUrl == null && vipLabel == null) return null
        return PluginAccountInfo(id = id, nickname = nickname, avatarUrl = avatarUrl, vipLabel = vipLabel)
    }

    private fun parseTopLevelAccountFallback(obj: JsonObject): PluginAccountInfo? {
        val nickname = obj.str("nickname")
        val avatarUrl = MusicFreePluginAdapter.normalizeHttpUrl(obj.str("avatarUrl") ?: obj.str("avatar"))
        val vipLabel = obj.str("vipLabel")
        if (nickname == null && avatarUrl == null && vipLabel == null) return null
        return PluginAccountInfo(id = null, nickname = nickname, avatarUrl = avatarUrl, vipLabel = vipLabel)
    }

    private fun parseQrStatus(raw: String?): PluginQrStatus =
        when (raw?.trim()?.uppercase(Locale.ROOT)) {
            "WAITING" -> PluginQrStatus.WAITING
            "SCANNED" -> PluginQrStatus.SCANNED
            "EXPIRED" -> PluginQrStatus.EXPIRED
            "AUTHORIZED" -> PluginQrStatus.AUTHORIZED
            else -> PluginQrStatus.ERROR
        }

    private fun localizedQrInvalidCredentialsMessage(): String =
        if (adapter.currentLanguage().startsWith("zh", ignoreCase = true)) {
            QR_INVALID_CREDENTIALS_MESSAGE_ZH
        } else {
            QR_INVALID_CREDENTIALS_MESSAGE_EN
        }

    private companion object {
        const val AUTH_STATE_FILE_NAME = "auth_state.enc"
        const val QR_INVALID_CREDENTIALS_MESSAGE_ZH = "未获取到有效登录凭据，请重试"
        const val QR_INVALID_CREDENTIALS_MESSAGE_EN = "No valid login credentials received. Please try again."
        val EXPLICIT_UNAUTHENTICATED_ERROR_CODES = setOf(
            PluginErrorCode.AUTH_REQUIRED,
            PluginErrorCode.AUTH_EXPIRED,
            PluginErrorCode.VERIFICATION_REQUIRED,
        )
    }
}
