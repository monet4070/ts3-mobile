package io.github.ts3mobile.app.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AppLocaleContextTest {
    @Test
    fun storedValuesResolveExpectedLanguage() {
        assertEquals(AppLanguage.FOLLOW_SYSTEM, resolveAppLanguageFromStored(null))
        assertEquals(AppLanguage.FOLLOW_SYSTEM, resolveAppLanguageFromStored("system"))
        assertEquals(AppLanguage.ZH_CN, resolveAppLanguageFromStored("zh-CN"))
        assertEquals(AppLanguage.EN, resolveAppLanguageFromStored("en"))
        assertEquals(AppLanguage.FOLLOW_SYSTEM, resolveAppLanguageFromStored("unknown-value"))
    }

    @Test
    fun languageTagsResolveSupportedLocalesAndFallbackToSystem() {
        assertEquals(AppLanguage.FOLLOW_SYSTEM, resolveAppLanguageFromTag(null))
        assertEquals(AppLanguage.FOLLOW_SYSTEM, resolveAppLanguageFromTag("   "))
        assertEquals(AppLanguage.ZH_CN, resolveAppLanguageFromTag("zh"))
        assertEquals(AppLanguage.ZH_CN, resolveAppLanguageFromTag("zh-CN"))
        assertEquals(AppLanguage.ZH_CN, resolveAppLanguageFromTag("zh-Hans-CN"))
        assertEquals(AppLanguage.ZH_CN, resolveAppLanguageFromTag("zh_TW"))
        assertEquals(AppLanguage.EN, resolveAppLanguageFromTag("en"))
        assertEquals(AppLanguage.EN, resolveAppLanguageFromTag("en-US"))
        assertEquals(AppLanguage.EN, resolveAppLanguageFromTag("en_GB"))
        assertEquals(AppLanguage.FOLLOW_SYSTEM, resolveAppLanguageFromTag("de-DE"))
    }
}
