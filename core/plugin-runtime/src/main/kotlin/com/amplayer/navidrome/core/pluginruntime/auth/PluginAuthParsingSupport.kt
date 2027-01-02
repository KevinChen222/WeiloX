package com.amplayer.navidrome.core.pluginruntime.auth

import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.str
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginQrStatus
import com.amplayer.navidrome.core.source.PluginWebAuthSessionMetadata
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
internal data class PersistedAuthStateDto(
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

internal object PluginAuthParsingSupport {

    fun mergeQrAndRefreshedAccount(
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

    fun parseAccountInfo(obj: JsonObject?): PluginAccountInfo? {
        if (obj == null) return null
        val id = obj.str("id")
        val nickname = obj.str("nickname") ?: obj.str("name")
        val avatarUrl = MusicFreePluginAdapter.normalizeHttpUrl(obj.str("avatarUrl") ?: obj.str("avatar"))
        val vipLabel = obj.str("vipLabel")
        if (id == null && nickname == null && avatarUrl == null && vipLabel == null) return null
        return PluginAccountInfo(id = id, nickname = nickname, avatarUrl = avatarUrl, vipLabel = vipLabel)
    }

    fun parseTopLevelAccountFallback(obj: JsonObject): PluginAccountInfo? {
        val nickname = obj.str("nickname")
        val avatarUrl = MusicFreePluginAdapter.normalizeHttpUrl(obj.str("avatarUrl") ?: obj.str("avatar"))
        val vipLabel = obj.str("vipLabel")
        if (nickname == null && avatarUrl == null && vipLabel == null) return null
        return PluginAccountInfo(id = null, nickname = nickname, avatarUrl = avatarUrl, vipLabel = vipLabel)
    }

    fun parseQrStatus(raw: String?): PluginQrStatus =
        when (raw?.trim()?.uppercase(Locale.ROOT)) {
            "WAITING" -> PluginQrStatus.WAITING
            "SCANNED" -> PluginQrStatus.SCANNED
            "EXPIRED" -> PluginQrStatus.EXPIRED
            "AUTHORIZED" -> PluginQrStatus.AUTHORIZED
            else -> PluginQrStatus.ERROR
        }
}
