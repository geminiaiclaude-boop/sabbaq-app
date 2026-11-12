package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The learning screen speaks in words, not telemetry codes (owner, 2026-11-12: «شاشة التعلم تعرض اشياء غير مفهومة»). */
class LearningScreenWordsTest {
    @Test fun the_read_failures_are_sentences() {
        assertEquals("جيني", AdminFleet.appName("jeeny", ar = true))
        for ((stage, reason) in listOf("OFFER_NOT_PARSED" to "no_accept", "OFFER_NOT_PARSED" to "no_minutes",
                "OFFER_NOT_PARSED" to "manual_accept:no_accept", "ROOT_UNAVAILABLE" to "root_unavailable")) {
            val label = AdminDiagnostics.reasonLabel(stage, reason)
            assertFalse("$reason shown as a code: $label", label.contains('_'))
        }
    }

    @Test fun the_card_prints_no_raw_stage_or_reason() {
        val card = File("src/main/java/app/sabbaq/ui/admin/AdminFleetCards.kt").readText()
        assertFalse(card.contains("\${it.stage}/\${it.reason}"))
        assertTrue(card.contains("R.string.ad_learning_miss_line") && card.contains("R.string.ad_learning_no_proposals"))
    }
}
