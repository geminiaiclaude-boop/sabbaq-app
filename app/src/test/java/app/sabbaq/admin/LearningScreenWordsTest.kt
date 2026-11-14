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
        // The accept signatures were printed raw («jeeny 24.0.0 · aw=9,vid=none,n=212: 3»), one row per node count.
        assertFalse(card.contains("\${it.detail}"))
        assertTrue(card.contains("AdminFleet.acceptWays(") && card.contains("R.string.ad_learning_candidate_counts"))
    }

    // The owner's screenshot of 2026-11-14: «عرض لم يُقرأ كاملًا (no_minutes)» and rows of «aaaaaaaa | ااااا».
    @Test fun a_sample_reads_as_words() {
        assertEquals("الدقائق لم تُقرأ", AdminFleet.missingPart("no_minutes", ar = true))
        assertEquals(listOf("يبعُد دقائق", "… 6728", "قبول العرض"),
            AdminFleet.readableTexts(listOf("aaaaaaaaaaaaaaaaaaa", "يبعُد دقائق", "aaaa aaaaaa aaaa, 6728", "ااااا", "قبول العرض", "IIIII")))
        assertEquals(listOf("Bin Owf St"), AdminFleet.readableTexts(listOf("Bin Owf St")))
        val card = File("src/main/java/app/sabbaq/ui/admin/AdminFleetCards.kt").readText()
        assertFalse(card.contains("removePrefix(\"miss_\")})"))
        assertTrue(card.contains("AdminFleet.readableTexts(smp.texts)"))
    }

    @Test fun confirmed_accepts_are_one_line_per_version_and_way() {
        val rows = listOf(
            AdminFleet.Signature("jeeny", "24.0.0", "aw=9,vid=none,n=212", 3),
            AdminFleet.Signature("jeeny", "24.0.0", "aw=9,vid=none,n=230", 4),
            AdminFleet.Signature("jeeny", "23.18.6", "aw=9,vid=none,n=190", 2),
            AdminFleet.Signature("jeeny", "24.0.0", "f=fare", 9),           // a screen-profile result, not an accept
            AdminFleet.Signature("jeeny", "24.0.0", "", 5),                 // a trip screen without a map button
            AdminFleet.Signature("bolt", "6.1", "aw=-1,vid=none,n=80", 1),
        )
        val ways = AdminFleet.acceptWays(rows)
        assertEquals(3, ways.size)
        assertEquals(7L, ways.first().count)
        assertEquals("بكلمة «قبول»", AdminFleet.acceptWayLabel(ways.first(), ar = true))
        assertEquals("بموضع الزر في شاشة العرض", AdminFleet.acceptWayLabel(ways.first { it.provider == "bolt" }, ar = true))
        assertEquals("بالزر المتعلَّم «accept_btn»",
            AdminFleet.acceptWayLabel(AdminFleet.AcceptWay("jeeny", "24.0.0", -2, "accept_btn", 1), ar = true))
        for (w in ways) assertFalse(AdminFleet.acceptWayLabel(w, ar = true).contains('='))
    }
}
