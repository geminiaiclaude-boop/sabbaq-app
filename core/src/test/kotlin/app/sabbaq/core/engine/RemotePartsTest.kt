package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** What was built on 2026-11-07 is fixed from the server, without an update: drivers rarely update. */
class RemotePartsTest {
    private fun policy(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":7,"body":$body}""") as JsonObject).getOrThrow()
    private fun root(vararg kids: FakeNode) = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = kids.toList())

    @Test fun no_policy_keeps_every_built_in_value() {
        val d = EnginePolicy.DEFAULT
        assertEquals(TripMode.PETRA_GO_OFFLINE, d.list("trip.petra_go_offline"))
        assertEquals(DeviceSetup.NO_RESTRICTIONS, d.list("setup.no_restrictions"))
        assertEquals(120L, d.timing.priceHoldMs)
        assertTrue(d.switches.splitFare && d.switches.tripMode && d.switches.setupMoves)
    }

    @Test fun a_new_trip_word_works_without_an_update() {
        val p = policy("""{"schema":4,"lists":{"trip.petra_go_offline":{"add":["خارج الخدمة"]}}}""")
        val go = FakeNode(text = "خارج الخدمة", isClickable = true)
        assertTrue(TripMode.petraStep(root(go)) is TripStep.Wait)
        assertSame(go, (TripMode.petraStep(root(go), p) as TripStep.Tap).node)
    }

    @Test fun a_new_settings_word_works_without_an_update() {
        val p = policy("""{"schema":4,"lists":{"setup.no_restrictions":{"add":["غير محدود"]}}}""")
        val choice = FakeNode(text = "غير محدود", isSelected = true, rect = Bounds(40, 300, 340, 360))
        assertFalse(DeviceSetup.isCorrect(DeviceSetup.Family.XIAOMI, DeviceSetup.Step.BATTERY, root(choice)))
        assertTrue(DeviceSetup.isCorrect(DeviceSetup.Family.XIAOMI, DeviceSetup.Step.BATTERY, root(choice), policy = p))
    }

    @Test fun maps_and_reader_words_come_from_the_policy() {
        val p = policy("""{"schema":4,"lists":{"maps.jeeny":{"add":["الملاحة"]},"jeeny.spoken_minutes":{"add":["دقيقة واحدة"]}}}""")
        val button = FakeNode(text = "الملاحة", isClickable = true)
        assertNull(DirectionsButton.find(root(button), RideApp.JEENY))
        assertSame(button, DirectionsButton.find(root(button), RideApp.JEENY, p))
        assertTrue("دقيقة واحدة" in p.list("jeeny.spoken_minutes"))
    }

    @Test fun timings_and_switches_turn_from_the_server() {
        val p = policy("""{"schema":4,"timing":{"click_retry_gap_ms":100,"click_retry_window_ms":300,"price_hold_ms":0},"switches":{"trip_mode":false,"split_fare":false}}""")
        assertEquals(listOf(100L, 200L, 300L), PostClickRetry.delays("jeeny", p.timing).toList())
        assertEquals(0L, PartialFrame.priceHoldMs(true, null, true, 0L, p.timing.priceHoldMs))
        assertFalse(p.switches.tripMode)
        assertFalse(p.switches.splitFare)
    }

    @Test fun older_phones_never_receive_these_parts() {
        val errors = EnginePolicy.parse(Json.parseToJsonElement("""{"version":7,"body":{"schema":3,"switches":{"trip_mode":false}}}""") as JsonObject)
            .exceptionOrNull() as EnginePolicy.Invalid
        assertTrue("schema_needs_4" in errors.errors)
    }

    @Test fun whole_words_only_for_bolt() {
        assertTrue(BoltScreenReader.hasWord("صافي 20", BoltScreenReader.NET_WORDS))
        assertTrue(BoltScreenReader.hasWord("Net: 20", BoltScreenReader.NET_WORDS))
        assertFalse(BoltScreenReader.hasWord("network error", BoltScreenReader.NET_WORDS))
    }
}
