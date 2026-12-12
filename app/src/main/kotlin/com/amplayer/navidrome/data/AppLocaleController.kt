package com.amplayer.navidrome.data

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList

/**
 * Native Android 14+ per-app locale controller backed by [LocaleManager].
 *
 * Uses [LocaleManager.setApplicationLocales] directly so [com.amplayer.navidrome.MainActivity]
 * stays a lightweight `ComponentActivity` with zero AppCompat overhead.
 */
object AppLocaleController {

    fun toLocaleList(preference: AppLanguagePreference): LocaleList = when (preference) {
        AppLanguagePreference.SYSTEM -> LocaleList.getEmptyLocaleList()
        AppLanguagePreference.ZH_CN -> LocaleList.forLanguageTags("zh-CN")
        AppLanguagePreference.EN -> LocaleList.forLanguageTags("en")
    }

    fun fromLocaleList(locales: LocaleList?): AppLanguagePreference {
        if (locales == null || locales.isEmpty) return AppLanguagePreference.SYSTEM
        val primary = locales[0] ?: return AppLanguagePreference.SYSTEM
        return if (primary.language.equals("zh", ignoreCase = true)) {
            AppLanguagePreference.ZH_CN
        } else {
            AppLanguagePreference.EN
        }
    }

    /**
     * Reads the currently active per-app locale from [LocaleManager], falling back to
     * [AppLanguagePreference.SYSTEM] when unavailable (e.g., unit tests).
     */
    fun readCurrentLanguagePreference(context: Context): AppLanguagePreference {
        val localeManager = runCatching {
            context.getSystemService(LocaleManager::class.java)
        }.getOrNull() ?: return AppLanguagePreference.SYSTEM
        return fromLocaleList(localeManager.applicationLocales)
    }

    /**
     * Applies [preference] via [LocaleManager.setApplicationLocales], guarding against redundant
     * calls when the target locale list already matches [LocaleManager.getApplicationLocales].
     *
     * @return `true` if `applicationLocales` was updated, `false` if already in sync or unavailable.
     */
    fun applyLanguage(
        context: Context,
        preference: AppLanguagePreference,
    ): Boolean {
        val localeManager = runCatching {
            context.getSystemService(LocaleManager::class.java)
        }.getOrNull() ?: return false
        val target = toLocaleList(preference)
        val current = localeManager.applicationLocales
        if (localeListsEqual(current, target)) {
            return false
        }
        localeManager.applicationLocales = target
        return true
    }

    /**
     * Synchronizes the persisted SharedPreferences language choice to [LocaleManager] on startup.
     * If the user has never explicitly selected a language in-app, preserves the system's per-app
     * locale setting untouched.
     */
    fun syncStoredLanguage(context: Context): Boolean {
        val stored = AppUiPreferencesRepository.readPersistedAppLanguageOrNull(context) ?: return false
        return applyLanguage(context, stored)
    }

    /**
     * Builds a localized [Context] immediately reflecting [preference] for synchronous consumers
     * (App Shortcuts, Glance Widgets) invoked right after [applyLanguage], before the system
     * finishes propagating the updated configuration to the Application context.
     */
    fun createLocalizedContext(
        context: Context,
        preference: AppLanguagePreference,
    ): Context {
        val targetLocales = when (preference) {
            AppLanguagePreference.SYSTEM -> Resources.getSystem().configuration.locales
            AppLanguagePreference.ZH_CN -> LocaleList.forLanguageTags("zh-CN")
            AppLanguagePreference.EN -> LocaleList.forLanguageTags("en")
        }
        val config = Configuration(context.resources.configuration).apply {
            setLocales(targetLocales)
        }
        return context.createConfigurationContext(config)
    }

    internal fun localeListsEqual(current: LocaleList?, target: LocaleList): Boolean {
        if (current == null || current.isEmpty) return target.isEmpty
        if (target.isEmpty) return false
        return current.toLanguageTags().equals(target.toLanguageTags(), ignoreCase = true)
    }
}
