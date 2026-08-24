package com.sonar.app

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.sonar.app.data.AppLanguage
import java.util.Locale

object LocaleHelper {
    private val systemDefaultLocale: Locale = Locale.getDefault()

    fun getLocale(language: AppLanguage): Locale = when (language) {
        AppLanguage.SYSTEM -> systemDefaultLocale
        AppLanguage.RU -> Locale.forLanguageTag("ru")
        AppLanguage.EN -> Locale.forLanguageTag("en")
    }

    fun wrap(context: Context, language: AppLanguage): Context {
        val locale = getLocale(language)
        runCatching { Locale.setDefault(locale) }
        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            config.setLocales(LocaleList(locale))
        }
        return context.createConfigurationContext(config)
    }

    fun applyLanguage(language: AppLanguage) {
        val locale = getLocale(language)
        runCatching { Locale.setDefault(locale) }

        val locales = when (language) {
            AppLanguage.SYSTEM -> LocaleListCompat.getEmptyLocaleList()
            AppLanguage.RU -> LocaleListCompat.forLanguageTags("ru")
            AppLanguage.EN -> LocaleListCompat.forLanguageTags("en")
        }
        runCatching { AppCompatDelegate.setApplicationLocales(locales) }
    }
}
