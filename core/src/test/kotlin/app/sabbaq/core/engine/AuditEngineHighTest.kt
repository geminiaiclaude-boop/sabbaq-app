package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Test

/** The batch-12 audit's high findings in the engine (docs/AUDIT_BATCH12_VERDICTS.md), each failing on the old code. */
class AuditEngineHighTest {
    private fun screen(vararg nodes: FakeNode) = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = nodes.toList())

    /** A1-04: an English Jeeny card with «Accept» and «Pickup location» is the offer still there, not a trip. */
    @Test fun a1_04_an_offer_card_with_a_trip_like_line_is_still_the_offer() {
        val card = screen(FakeNode(text = "Pickup location", rect = Bounds(60, 1500, 1020, 1560)),
            FakeNode(text = "Accept", isClickable = true, rect = Bounds(60, 2136, 1020, 2280)))
        assertEquals(PostAcceptOutcome.StillOffer, PostAcceptVerifier.verify(card, app = RideApp.JEENY))
        val marked = screen(FakeNode(description = JeenyScreenReader.OFFER_SCREEN, rect = Bounds(0, 997, 1080, 2400)),
            FakeNode(text = "Navigate", rect = Bounds(60, 1500, 1020, 1560)))
        assertEquals(PostAcceptOutcome.StillOffer, PostAcceptVerifier.verify(marked, app = RideApp.JEENY))
        val trip = screen(FakeNode(text = "Pickup location", rect = Bounds(60, 1500, 1020, 1560)))
        assertEquals(PostAcceptOutcome.Confirmed(null), PostAcceptVerifier.verify(trip, app = RideApp.JEENY))
    }
    /** A1-06: a delayed tap that is no longer the one waiting sends nothing, with or without a button. */
    @Test fun a1_06_a_replaced_tap_is_not_sent_after_the_delay() {
        val blind = PendingRide(null, null, null, 0, 0L, 100L, 100L)
        val other = PendingRide(25.0, 4, null, 7, 0L, 200L, 0L)
        assertEquals(PostClickRetry.AfterDelay.LEAVE, PostClickRetry.afterDelay(blind, other, null, hadNode = false))
        assertEquals(PostClickRetry.AfterDelay.LEAVE, PostClickRetry.afterDelay(blind, null, null, hadNode = false))
        assertEquals(PostClickRetry.AfterDelay.TAP_AS_READ, PostClickRetry.afterDelay(blind, blind, null, hadNode = false))
    }
    /** A1-07: «25 مستلام» is a fare, not a distance; «20 Mina» is no time; «1,500 SAR» is fifteen hundred. */
    @Test fun a1_07_units_times_and_thousands_read_as_written() {
        val lex = JeenyLexicon(policy = EnginePolicy.DEFAULT)
        assertEquals(false, lex.unit.found("25 مستلام"))
        assertEquals(true, lex.unit.found("900 م"))
        assertEquals(true, lex.unit.found("12 كم"))
        assertEquals(true, lex.unit.found("3 كيلومتر"))
        assertEquals(null, lex.time.group("Exit 20 Mina Street", 1))
        assertEquals("5", lex.time.group("5 mins", 1))
        assertEquals("7", lex.time.group("7 min away", 1))
        assertEquals("4", lex.time.group("يبعد 4 دقائق", 1))
        assertEquals(1500.0, JeenyLexicon.priceAmount("1,500 SAR"))
        assertEquals(1250.5, JeenyLexicon.priceAmount("SAR 1,250.50"))
        assertEquals(25.5, JeenyLexicon.priceAmount("25,50 SAR"))
        assertEquals(2.75, JeenyLexicon.priceAmount("2,750 JOD"))
        assertEquals("1,500", JeenyLexicon.firstNumber("1,500 m"))
    }
    /** A1-08: a fare written on the time line is read; a bare number before the real fare does not end the read. */
    @Test fun a1_08_the_fare_on_the_time_line_and_after_a_bare_number() {
        var top = 1000
        fun line(text: String) = FakeNode(text = text, rect = Bounds(60, top, 1020, top + 60).also { top += 70 })
        val accept = FakeNode(text = "قبول العرض", isClickable = true, rect = Bounds(60, 2136, 1020, 2280))
        val together = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(line("يبعد 4 دقائق • 25.50 ر.س"), line("حي النرجس"),
            line("حي الملقا"), accept))
        val read = JeenyScreenReader(EngineConfig()) { 0L }.read(together, 2400)!!
        assertEquals(25.5, read.price!!, 1e-9)
        assertEquals(4, read.minutes)
        top = 1000
        val ratingFirst = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(line("ر.س"), line("4.9"), line("يبعد 5 دقائق"),
            accept, FakeNode(rect = Bounds(0, 1700, 1080, 2000), children = listOf(line("35.00 ر.س")))))
        assertEquals(35.0, JeenyScreenReader(EngineConfig()) { 0L }.read(ratingFirst, 2400)!!.price!!, 1e-9)
    }
    /** A1-09: direction marks do not break a word; include mode without a word rejects no unknown destination. */
    @Test fun a1_09_direction_marks_and_include_without_words() {
        assertEquals(DecisionEngine.fold("حي المطار"), DecisionEngine.fold("حي \u200fالمطار\u2069"))
        val cfg = EngineConfig(destHomeMode = DestinationMode.INCLUDE, destCheckEnabled = true, destIncludeRejectOnUnknown = true, destKeywords = "")
        val ride = ParsedRide(price = 20.0, minutes = 4, addressAmbiguous = true, provider = "jeeny")
        assertEquals(null, DecisionEngine.conditions(ride, cfg).reason?.takeIf { it == "include_no_dest_safe_reject" })
        val withWord = cfg.copy(destKeywords = "المطار")
        assertEquals("include_no_dest_safe_reject", DecisionEngine.conditions(ride, withWord).reason)
    }
    /** A1-17: a weak accept word does not start the unknown-minutes clock. */
    @Test fun a1_17_a_weak_word_starts_no_minutes_clock() {
        assertEquals(0L, PartialFrame.minutesMissingSince(0L, "no_minutes", "p=1,m=0,a=1,aw=3,as=0,t=0,n=40", 1_000L))
        assertEquals(1_000L, PartialFrame.minutesMissingSince(0L, "no_minutes", "p=1,m=0,a=1,aw=0,as=1,t=0,n=40", 1_000L))
    }
    /** A1-18: a game named «سباق السيارات» is not Sabbaq's row in a settings list. */
    @Test fun a1_18_only_sabbaqs_own_row_is_its_row() {
        assertEquals(false, DeviceSetup.showsApp(screen(FakeNode(text = "سباق السيارات", rect = Bounds(0, 500, 1080, 600)))))
        assertEquals(true, DeviceSetup.showsApp(screen(FakeNode(text = "سبّاق", rect = Bounds(0, 500, 1080, 600)))))
        assertEquals(true, DeviceSetup.showsApp(screen(FakeNode(text = "Sabbaq", rect = Bounds(0, 500, 1080, 600)))))
    }
}
