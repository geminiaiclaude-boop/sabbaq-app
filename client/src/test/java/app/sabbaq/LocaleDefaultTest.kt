package app.sabbaq

import java.util.Locale
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sabbaq opens in Arabic whatever the device's language, until the user picks English (owner, 2026-11-08). */
class LocaleDefaultTest {
    private val previous = Locale.getDefault()

    @After fun restore() {
        Locale.setDefault(previous)
        LocaleManager.testLanguage = null
    }

    @Test fun an_english_device_opens_in_arabic_when_nothing_was_chosen() {
        Locale.setDefault(Locale.ENGLISH)
        assertTrue(LocaleManager.isArabic())
    }

    @Test fun the_users_choice_wins_over_the_default() {
        Locale.setDefault(Locale.forLanguageTag("ar"))
        LocaleManager.testLanguage = LocaleManager.Language.ENGLISH
        assertFalse(LocaleManager.isArabic())
    }
}
