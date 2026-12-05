package app.sabbaq

import android.content.Context
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/**
 * The app's language. Arabic unless the user chose English (owner, 2026-11-08): the device's language is not
 * followed, so an English-language phone opens Sabbaq in Arabic too. English is the default resource set and
 * Arabic lives in values-ar, so [restore] sets Arabic as the app's language at process start when nothing
 * was chosen.
 *
 * On Android 13+ the framework stores the per-app language itself. Below that, the choice is
 * kept here and re-applied at process start ([restore]). AndroidX's own `autoStoreLocales` is
 * deliberately off: on its first run on Android 13+ it copies its (empty) storage over the
 * framework's per-app language and can silently wipe a language the user already chose.
 */
object LocaleManager {
    /** The languages offered in the in-app switcher, in display order. */
    enum class Language(val tag: String) { ARABIC("ar"), ENGLISH("en") }

    private const val PREFS = "sabbaq_locale"
    private const val KEY_LANGUAGE = "language"

    /** The language used when the user has not chosen one. */
    val DEFAULT = Language.ARABIC

    /** A JVM unit test's stand-in for the per-app language, which needs Android to set. */
    @androidx.annotation.VisibleForTesting
    internal var testLanguage: Language? = null

    /** The language in force now, or null before [restore] applied the default. */
    fun current(): Language? {
        testLanguage?.let { return it }
        cached?.let { return it.language }
        val tag = runCatching {
            AppCompatDelegate.getApplicationLocales().takeUnless { it.isEmpty }?.get(0)?.language
        }.getOrNull()
        return Language.entries.firstOrNull { it.tag == tag }.also { cached = Cached(it) }
    }

    // The language read once and kept until it changes (set, restore, a configuration change): on Android 13+ every
    // read asked the system's locale service, hundreds of times over notifications and services (audit A3-21).
    private class Cached(val language: Language?)
    @Volatile private var cached: Cached? = null

    /** The system may change the app's language (its per-app setting): read it again (App.onConfigurationChanged). */
    fun invalidate() { cached = null }

    /** True when Arabic is what the user sees right now: chosen, or the default when nothing was chosen. */
    fun isArabic(): Boolean = (current() ?: DEFAULT) == Language.ARABIC

    /** Applies the user's choice; AndroidX recreates the activities. */
    fun set(context: Context, language: Language) {
        if (Build.VERSION.SDK_INT < 33) {
            prefs(context).edit().putString(KEY_LANGUAGE, language.tag).apply()
        }
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(language.tag))
        cached = Cached(language)
        // The floating button is no activity, so nothing recreates it: it is rebuilt in the new language.
        runCatching { app.sabbaq.fleet.FloatingBubble.refresh() }
        // Nor the services' ongoing notifications (audit F-06).
        runCatching { app.sabbaq.service.KeeperService.languageChanged() }
        runCatching { app.sabbaq.service.FloatingControlService.languageChanged() }
    }

    /**
     * At process start, before any activity: re-applies a stored choice below Android 13 (the framework keeps it
     * from 13), and applies Arabic when the user never chose, whatever the device's language.
     */
    fun restore(context: Context) {
        val tag = if (Build.VERSION.SDK_INT >= 33) {
            if (current() != null) return
            DEFAULT.tag
        } else {
            prefs(context).getString(KEY_LANGUAGE, null)?.takeIf { stored -> Language.entries.any { it.tag == stored } } ?: DEFAULT.tag
        }
        runCatching { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag)) }
        cached = null
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
