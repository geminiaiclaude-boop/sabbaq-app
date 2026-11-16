package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Schema 2 of the engine policy (0038): what a Jeeny offer without a minutes number becomes, how
 * unknown minutes meet a time condition, and the lists that used to need an app update.
 */
class EnginePolicyReadingTest {
    private fun parse(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":3,"body":$body}""") as JsonObject)
    private fun policy(body: String) = parse(body).getOrThrow()
    private fun errors(body: String) = (parse(body).exceptionOrNull() as EnginePolicy.Invalid).errors
    private fun row(y: Int) = Bounds(40, y, 1040, y + 80)

    /** The field screen of 2026-11-04: fare, accept, and «يبعُد دقائق» with no number. */
    private fun noNumberScreen(time: String = "يبعُد دقائق") = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
        FakeNode(text = time, rect = row(1400)),
        FakeNode(text = "⃁ 6.89", rect = row(1500)),
        FakeNode(text = "قبول العرض", className = "android.widget.Button", isClickable = true, rect = Bounds(80, 2180, 1000, 2310)),
    ))

    private fun read(config: EngineConfig, settled: Boolean = true, root: FakeNode = noNumberScreen()) =
        JeenyScreenReader(config) { 0L }.read(root, 2400, minutesSettled = settled)

    @Test fun by_default_the_settled_offer_is_read_with_unknown_minutes() {
        val ride = read(EngineConfig())
        assertNotNull(ride?.acceptNode)
        assertNull(ride!!.minutes)
        assertEquals(6.89, ride.price!!, 0.001)
        assertEquals("unknown", ride.minutesSource)
    }

    @Test fun a_number_that_may_still_be_drawn_stays_a_miss_so_it_can_be_read_again() {
        val reader = JeenyScreenReader(EngineConfig()) { 0L }
        assertNull(reader.read(noNumberScreen(), 2400)?.acceptNode)
        assertEquals("no_minutes", reader.lastMiss)
        assertTrue(PartialFrame.worthRereading(reader.lastMiss!!, reader.lastMissDetail))
    }

    /** Field samples of 2026-11-06: a confirm dialog on a trip, with «تأكيد» as its only accept word. */
    @Test fun a_confirm_dialog_is_never_tapped_as_an_offer_with_unknown_minutes() {
        val dialog = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "سيتم تأكيد وصولك خلال دقائق", rect = row(1400)),
            FakeNode(text = "نعم", className = "android.widget.Button", isClickable = true, rect = Bounds(80, 2180, 1000, 2280)),
        ))
        val reader = JeenyScreenReader(EngineConfig()) { 0L }
        assertNull(reader.read(dialog, 2400, minutesSettled = true)?.acceptNode)
        assertEquals("no_minutes", reader.lastMiss)
    }

    @Test fun a_number_on_screen_always_wins() {
        val ride = read(EngineConfig(policy = policy("""{"schema":2,"reading":{"jeeny_missing_minutes":9}}""")), root = noNumberScreen("يبعُد 4 دقائق"))
        assertEquals(4, ride!!.minutes)
        assertEquals("read", ride.minutesSource)
    }

    @Test fun the_policy_can_restore_the_reference() {
        val reader = JeenyScreenReader(EngineConfig(policy = policy("""{"schema":2,"reading":{"jeeny_missing_minutes":"skip"}}"""))) { 0L }
        assertNull(reader.read(noNumberScreen(), 2400, minutesSettled = true)?.acceptNode)
        assertEquals("no_minutes", reader.lastMiss)
    }

    @Test fun the_policy_can_fix_the_minutes() {
        val ride = read(EngineConfig(policy = policy("""{"schema":2,"reading":{"jeeny_missing_minutes":5}}""")))
        assertEquals(5, ride!!.minutes)
        assertEquals("fixed", ride.minutesSource)
    }

    @Test fun a_time_phrase_stands_for_minutes_without_waiting() {
        val config = EngineConfig(policy = policy("""{"schema":2,"reading":{"jeeny_time_phrases":[{"text":"أقل من دقيقة","minutes":1}]}}"""))
        val ride = read(config, settled = false, root = noNumberScreen("يبعُد أقل من دقيقة"))
        assertEquals(1, ride!!.minutes)
        assertEquals("phrase", ride.minutesSource)
    }

    @Test fun a_screen_that_never_speaks_about_time_is_not_an_offer() {
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "⃁ 6.89", rect = row(1500)),
            FakeNode(text = "قبول العرض", className = "android.widget.Button", isClickable = true, rect = Bounds(80, 2180, 1000, 2310)),
        ))
        assertNull(read(EngineConfig(), root = root)?.acceptNode)
    }

    private val unknownRide get() = read(EngineConfig())!!

    @Test fun unknown_minutes_never_approve_an_or_condition_by_themselves() {
        val config = EngineConfig(priceEnabled = true, minPrice = 50.0, timeEnabled = true, minTime = 0, maxTime = 5, logicMode = LogicMode.OR)
        assertFalse(DecisionEngine.decide(unknownRide, config).accept)
    }

    @Test fun unknown_minutes_leave_the_price_to_decide_under_and() {
        val low = EngineConfig(priceEnabled = true, minPrice = 50.0, timeEnabled = true, minTime = 0, maxTime = 5, logicMode = LogicMode.AND)
        val ok = low.copy(minPrice = 5.0)
        assertFalse(DecisionEngine.decide(unknownRide, low).accept)
        assertTrue(DecisionEngine.decide(unknownRide, ok).accept)
    }

    @Test fun a_time_condition_alone_does_not_refuse_what_it_cannot_measure() {
        val config = EngineConfig(timeEnabled = true, minTime = 0, maxTime = 5)
        assertTrue(DecisionEngine.decide(unknownRide, config).accept)
    }

    @Test fun the_policy_can_make_unknown_minutes_fail_a_time_condition() {
        val p = policy("""{"schema":2,"reading":{"unknown_time":"fail"}}""")
        val config = EngineConfig(policy = p, priceEnabled = true, minPrice = 5.0, timeEnabled = true, minTime = 0, maxTime = 5, logicMode = LogicMode.AND)
        assertFalse(DecisionEngine.decide(unknownRide, config).accept)
    }

    @Test fun the_new_lists_keep_the_built_in_words_and_follow_the_policy() {
        assertEquals(PostAcceptVerifier.ACTIVE_RIDE, EnginePolicy.DEFAULT.list("verify.active_ride"))
        assertEquals(PostAcceptVerifier.STILL_OFFER, EnginePolicy.DEFAULT.list("verify.still_offer"))
        assertEquals(OfferSignal.WORDS, EnginePolicy.DEFAULT.list("host.offer_signal"))
        val p = policy("""{"schema":2,"lists":{"verify.active_ride":{"add":["انطلقنا الآن"]}}}""")
        val screen = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(FakeNode(text = "انطلقنا الآن", rect = row(400))))
        assertEquals(PostAcceptOutcome.Inconclusive, PostAcceptVerifier.verify(screen))
        assertEquals(PostAcceptOutcome.Confirmed(null), PostAcceptVerifier.verify(screen, p))
    }

    @Test fun a_schema_two_part_must_declare_schema_two() {
        assertTrue("schema_needs_2" in errors("""{"schema":1,"reading":{"unknown_time":"fail"}}"""))
        assertTrue("schema_needs_2" in errors("""{"reading":{"unknown_time":"fail"}}"""))
        assertTrue("schema_needs_2" in errors("""{"lists":{"host.offer_signal":{"add":["kk"]}}}"""))
        assertTrue("schema" in errors("""{"schema":${EnginePolicy.SCHEMA + 1}}"""))
        assertTrue("schema_needs_3" in errors("""{"schema":2,"switches":{"post_click_retry":false}}"""))
        assertFalse(parse("""{"schema":3,"switches":{"post_click_retry":false}}""").getOrThrow().switches.postClickRetry)
        assertTrue(parse("""{"schema":1,"lists":{"jeeny.accept":{"add":["خذها"]}}}""").isSuccess)
    }

    @Test fun bad_reading_values_are_named() {
        assertTrue("reading:jeeny_missing_minutes" in errors("""{"schema":2,"reading":{"jeeny_missing_minutes":61}}"""))
        assertTrue("reading:jeeny_missing_minutes" in errors("""{"schema":2,"reading":{"jeeny_missing_minutes":1.5}}"""))
        assertTrue("reading:jeeny_missing_minutes" in errors("""{"schema":2,"reading":{"jeeny_missing_minutes":"never"}}"""))
        assertTrue("reading:unknown_time" in errors("""{"schema":2,"reading":{"unknown_time":true}}"""))
        assertTrue("reading:jeeny_time_phrases" in errors("""{"schema":2,"reading":{"jeeny_time_phrases":[{"text":"x","minutes":121}]}}"""))
        assertTrue("reading:jeeny_time_phrases" in errors("""{"schema":2,"reading":{"jeeny_time_phrases":[{"text":"   ","minutes":1}]}}"""))
        assertTrue("unknown_reading:zz" in errors("""{"schema":2,"reading":{"zz":1}}"""))
        assertTrue("reading" in errors("""{"schema":2,"reading":5}"""))
    }
}
