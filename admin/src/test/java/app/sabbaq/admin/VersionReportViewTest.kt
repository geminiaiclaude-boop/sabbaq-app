package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Owner, 2026-11-17: «حسن عرض بطاقة الإصدارات والاجهزة». The card was one dense line per build whose «accept» rate was
 * confirmed of matched offers, raw maker codes and raw exit codes («low_memory»).
 */
class VersionReportViewTest {
    private fun row(running: Boolean? = true, taps: Long? = 20, confirmed: Long = 18, crashes: Long = 0, misses: Long = 2, unconfirmed: Long = 2) =
        AdminFleet.VersionRow("2.0.4-20261117.1000", devices = 4, drivers = 4, accepted = 40, confirmed = confirmed, unconfirmed = unconfirmed,
            readMisses = misses, rejected = 100, crashes = crashes, systemKills = 2, tapP50Ms = 110, running = running, offers = 140, taps = taps)

    @Test fun the_accept_rate_is_confirmed_of_taps() {
        assertEquals(90, VersionReportView.acceptRate(row()))
        assertEquals("before 0093, of matched offers", 45, VersionReportView.acceptRate(row(taps = null, unconfirmed = 0)))
        // Gemini 279 #140: of the taps with an outcome, as every admin page; taps with none yet do not count against it.
        assertEquals(90, VersionReportView.acceptRate(row(taps = 40)))
        assertEquals(99, VersionReportView.readRate(row()))
    }

    @Test fun each_build_has_a_verdict() {
        assertEquals(VersionReportView.Tone.GOOD, VersionReportView.verdict(row()).second)
        assertEquals(VersionReportView.Tone.BAD, VersionReportView.verdict(row(crashes = 3)).second)
        assertEquals(VersionReportView.Tone.BAD, VersionReportView.verdict(row(misses = 60)).second)
        assertEquals(VersionReportView.Tone.BAD, VersionReportView.verdict(row(confirmed = 5, unconfirmed = 15)).second)
        val stopped = VersionReportView.verdict(row(running = false))
        assertTrue(stopped.first, "التحديث الإجباري" in stopped.first)
    }

    @Test fun every_number_is_named() {
        val facts = VersionReportView.facts(row()).toMap()
        assertEquals("90% · 18 من 20 نقرة لها نتيجة", facts["القبول المؤكد"])
        assertEquals("4 أجهزة · 4 سائقين", facts["الأجهزة والسائقون"])
        assertTrue(facts.getValue("إيقاف أندرويد لسبّاق"), "0.1 لكل جهاز يوميًا" in facts.getValue("إيقاف أندرويد لسبّاق"))
    }

    @Test fun makers_and_android_s_reasons_are_words() {
        assertEquals("سامسونج", VersionReportView.makerName("samsung"))
        assertEquals("ذاكرة الجوال امتلأت", VersionReportView.exitLabel("low_memory"))
        val reasons = VersionReportView.killReasons(listOf(
            AdminFleet.ExitRow("a", "low_memory", 3), AdminFleet.ExitRow("b", "low_memory", 4),
            AdminFleet.ExitRow("a", "user_requested", 9), AdminFleet.ExitRow("a", "signaled", 5)))
        assertEquals(listOf("low_memory" to 7L, "signaled" to 5L), reasons)
        assertTrue(VersionReportView.makerAdvice(AdminFleet.MakerRow("xiaomi", 3, 2, 1))!!.contains("شاومي"))
    }

    @Test fun the_card_draws_the_view_not_the_old_line() {
        val card = File("src/main/java/app/sabbaq/ui/admin/AdminFleetCards.kt").readText()
        assertTrue("VersionReportView.verdict(v)" in card && "VersionReportView.exitLabel(reason)" in card)
        assertFalse("v.confirmed * 100 / v.accepted" in card)
        assertTrue("function public.admin_version_report" in File("../supabase/migrations/0093_stats_per_build.sql").readText())
    }
}
