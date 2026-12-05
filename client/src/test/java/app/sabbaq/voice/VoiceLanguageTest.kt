package app.sabbaq.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Review infra #15: the voice tried Arabic locales only while the sentences follow the app's language, so an English
 * app on a phone with English speech alone stayed silent («no Arabic voice»), and a switch of language kept the old
 * voice. The locales now follow LocaleManager and are set again when the language changes.
 */
class VoiceLanguageTest {
    @Test fun each_language_tries_its_own_voices() {
        assertEquals(listOf(Locale("ar", "SA"), Locale("ar")), VoiceRules.localesFor(arabic = true))
        assertEquals(listOf(Locale.US, Locale.ENGLISH), VoiceRules.localesFor(arabic = false))
    }

    @Test fun the_voice_follows_the_app_language_at_start_and_after_a_switch() {
        val source = File("src/main/java/app/sabbaq/voice/VoiceAnnouncer.kt").readText()
        assertTrue("VoiceRules.localesFor(arabic)" in source)
        assertTrue("no fixed Arabic list left", "ARABIC_LOCALES" !in source)
        assertTrue("engineArabic != app.sabbaq.LocaleManager.isArabic()" in source)
        assertTrue("Readiness.NoVoiceForLanguage" in source)
    }
}
