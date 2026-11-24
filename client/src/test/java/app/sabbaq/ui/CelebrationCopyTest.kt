package app.sabbaq.ui

import app.sabbaq.celebrate.CelebrationMoment
import app.sabbaq.celebrate.Occasion
import java.time.Instant
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CelebrationCopyTest {
    private val now = Instant.parse("2026-10-21T12:00:00Z")
    private lateinit var previous: Locale

    @Before fun pinArabic() {
        previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("ar"))
    }

    @After fun restoreLocale() {
        Locale.setDefault(previous)
    }

    private fun all() = Occasion.entries.map { CelebrationMoment(it, until = now.plusSeconds(30L * 86_400), addedDays = 30, count = 100) }

    @Test
    fun every_occasion_has_its_own_words_colour_and_emblem() {
        val moments = all()
        assertEquals("headlines", moments.size, moments.map(CelebrationCopy::headline).toSet().size)
        assertEquals("badges", moments.size, moments.map(CelebrationCopy::badge).toSet().size)
        moments.forEach { assertTrue(it.occasion.name, CelebrationCopy.message(it).isNotBlank()) }
        // The paid ones share gold; every other occasion has its own colour.
        assertEquals(Occasion.entries.size - 1, Occasion.entries.map { CelebrationTheme.accent(it) }.toSet().size)
    }

    @Test
    fun the_numbers_are_in_the_words() {
        assertTrue(CelebrationCopy.headline(CelebrationMoment(Occasion.EXTENDED, addedDays = 30)).contains("30"))
        assertTrue(CelebrationCopy.headline(CelebrationMoment(Occasion.ACCEPT_MILESTONE, count = 250)).contains("250"))
        assertTrue(CelebrationCopy.notificationTitle(CelebrationMoment(Occasion.FIRST_ACCEPT)).startsWith("🎉"))
    }

    @Test
    fun days_left_round_up_and_never_go_negative() {
        assertEquals(30L, CelebrationCopy.daysLeft(now.plusSeconds(29L * 86_400 + 3 * 3600), now))
        assertEquals(1L, CelebrationCopy.daysLeft(now.plusSeconds(60), now))
        assertEquals(0L, CelebrationCopy.daysLeft(now.minusSeconds(60), now))
    }

    @Test
    fun validity_names_the_end_date_and_days() {
        val text = CelebrationCopy.validity(Instant.parse("2026-11-20T12:00:00Z"), now)!!
        assertTrue(text, text.startsWith("فعّال حتى "))
        assertTrue(text, "2026" in text && "30" in text)
        assertNull(CelebrationCopy.validity(now.minusSeconds(1), now))
        assertNull(CelebrationCopy.validity(null, now))
    }
}
