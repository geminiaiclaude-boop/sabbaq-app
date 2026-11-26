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
}
