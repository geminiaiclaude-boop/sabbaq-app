package app.sabbaq.core.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit reports 08–11, the parts first left (2026-11-26), each test failing on the code before its fix. */
class AuditReportsClosureTest {
    // 08 UPG-01.3: «No rejection penalty» held the word «reject» and was taken for the reject control.
    @Test fun upg01_3_a_latin_reject_word_is_whole_and_arabic_keeps_its_forms() {
        val lex = JeenyLexicon()
        assertFalse(lex.reject.found("No rejection penalty"))
        assertTrue(lex.reject.found("Reject"))
        assertTrue(lex.reject.found("reject offer"))
        assertTrue(lex.reject.found("رفض"))
        assertTrue("Arabic with its article still matches", lex.reject.found("الرفض"))
    }

    // 09 P0-5 (2): the full aim read on the main thread is measured in the fleet, in bands a telemetry reason allows.
    @Test fun p0_5_the_full_aim_read_is_reported_in_bands() {
        org.junit.Assert.assertEquals("aim_read.lt5", TouchAim.readReason(4))
        org.junit.Assert.assertEquals("aim_read.5_20", TouchAim.readReason(5))
        org.junit.Assert.assertEquals("aim_read.20_50", TouchAim.readReason(49))
        org.junit.Assert.assertEquals("aim_read.ge50", TouchAim.readReason(50))
        listOf(0L, 7L, 30L, 900L).forEach { assertTrue(Regex("^[a-z0-9_.:-]{1,48}$").matches(TouchAim.readReason(it))) }
    }
}
