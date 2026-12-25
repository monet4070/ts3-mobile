package io.github.ts3mobile.app.settings

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

internal enum class AppLanguage(
    val stored: String,
    val languageTag: String?,
) {
    FOLLOW_SYSTEM("system", null),
    ZH_CN("zh-CN", "zh-CN"),
    EN("en", "en"),
}

internal fun resolveAppLanguageFromStored(stored: String?): AppLanguage =
    AppLanguage.entries.firstOrNull { it.stored == stored } ?: AppLanguage.FOLLOW_SYSTEM

internal fun resolveAppLanguageFromTag(languageTag: String?): AppLanguage {
    val normalized = languageTag?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (normalized.isEmpty()) return AppLanguage.FOLLOW_SYSTEM
    return when {
        normalized == "zh" || normalized.startsWith("zh-") || normalized.startsWith("zh_") -> AppLanguage.ZH_CN
        normalized == "en" || normalized.startsWith("en-") || normalized.startsWith("en_") -> AppLanguage.EN
        else -> AppLanguage.FOLLOW_SYSTEM
    }
}

internal const val LOCALE_PREFS_NAME = "ts3_app_locale"
internal const val LOCALE_MIGRATION_KEY = "platform_locale_migration_done"
private const val LOCALE_PREFS_KEY = "language"

internal fun readStoredAppLanguage(context: Context): AppLanguage {
    val stored =
        runCatching {
            context.getSharedPreferences(LOCALE_PREFS_NAME, Context.MODE_PRIVATE)
                .getString(LOCALE_PREFS_KEY, null)
        }.getOrNull()
    return resolveAppLanguageFromStored(stored)
}

internal fun isLocaleMigrationDone(context: Context): Boolean =
    runCatching {
        context.getSharedPreferences(LOCALE_PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(LOCALE_MIGRATION_KEY, false)
    }.getOrDefault(false)

private fun markLocaleMigrationDone(context: Context) {
    runCatching {
        context.getSharedPreferences(LOCALE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(LOCALE_MIGRATION_KEY, true)
            .apply()
    }
}

/**
 * One-time upgrade from Android 12 and earlier: if the platform LocaleManager has no
 * application locales yet, apply an explicit legacy in-app language selection to it and
 * mark the migration complete so a later intentional "follow system" choice is preserved.
 */
internal fun migrateLegacyAppLocaleIfNeeded(context: Context): AppLanguage? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
    val manager = context.getSystemService(LocaleManager::class.java) ?: return null
    val existing = runCatching { manager.applicationLocales }.getOrNull()
    if (existing != null && !existing.isEmpty) {
        markLocaleMigrationDone(context)
        return null
    }
    val stored = readStoredAppLanguage(context)
    if (stored == AppLanguage.FOLLOW_SYSTEM) {
        markLocaleMigrationDone(context)
        return null
    }
    if (isLocaleMigrationDone(context)) return null
    val tag = stored.languageTag ?: return null
    val applied = runCatching { manager.applicationLocales = LocaleList.forLanguageTags(tag) }.isSuccess
    if (applied) markLocaleMigrationDone(context)
    return if (applied) stored else null
}

internal fun readCurrentAppLanguage(context: Context): AppLanguage {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val manager = context.getSystemService(LocaleManager::class.java)
        if (manager != null) {
            val locales = runCatching { manager.applicationLocales }.getOrNull()
            val primaryTag = locales?.takeIf { !it.isEmpty }?.get(0)?.toLanguageTag()
            if (primaryTag != null) return resolveAppLanguageFromTag(primaryTag)
            return migrateLegacyAppLocaleIfNeeded(context) ?: AppLanguage.FOLLOW_SYSTEM
        }
    }
    return readStoredAppLanguage(context)
}

/**
 * Wraps [base] with the stored in-app locale on API 26–32 without requiring AppCompat.
 * On API 33+, the platform per-app [LocaleManager] already configures every component context.
 */
internal fun wrapAppLocaleContext(base: Context): Context {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
    val selected = readStoredAppLanguage(base)
    val tag = selected.languageTag ?: return base
    val locale = Locale.forLanguageTag(tag)
    val config = Configuration(base.resources.configuration)
    config.setLocales(LocaleList(locale))
    return base.createConfigurationContext(config)
}

internal class AppLocaleController(initial: AppLanguage) {
    private val mutableLanguage = MutableStateFlow(initial)
    val language = mutableLanguage.asStateFlow()

    fun refresh(context: Context) {
        mutableLanguage.value = readCurrentAppLanguage(context)
    }

    /**
     * Persists and applies [target].
     * Returns `true` when the caller should manually recreate the Activity (API 26–32).
     */
    fun select(
        context: Context,
        target: AppLanguage,
    ): Boolean {
        val appContext = context.applicationContext
        val previous = readCurrentAppLanguage(appContext)
        persistStoredLanguage(appContext, target, synchronous = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)
        mutableLanguage.value = target
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val manager = appContext.getSystemService(LocaleManager::class.java)
            if (manager != null) {
                val locales =
                    if (target.languageTag == null) {
                        LocaleList.getEmptyLocaleList()
                    } else {
                        LocaleList.forLanguageTags(target.languageTag)
                    }
                val applied = runCatching { manager.applicationLocales = locales }.isSuccess
                if (applied) markLocaleMigrationDone(appContext)
                return false
            }
        }
        return previous != target
    }

    private fun persistStoredLanguage(
        context: Context,
        target: AppLanguage,
        synchronous: Boolean,
    ) {
        val editor =
            context.getSharedPreferences(LOCALE_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(LOCALE_PREFS_KEY, target.stored)
        if (synchronous) editor.commit() else editor.apply()
    }
}
